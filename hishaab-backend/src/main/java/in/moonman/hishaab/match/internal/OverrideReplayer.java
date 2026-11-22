package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.ingest.ReprocessingCompleted;
import in.moonman.hishaab.match.OverrideService.Field;
import in.moonman.hishaab.match.internal.OverrideAppliers.Outcome;
import in.moonman.hishaab.review.OverrideReapplier;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.shared.ApiException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-034 (R-034-3/4): after a reprocess, re-applies your field edits in {@code created_at} order to whatever
 * transaction now holds each anchor's evidence. After a full rebuild, edits with no transaction left — and review
 * answers whose question never came back — become {@code ORPHAN_OVERRIDE} questions. An edit whose transaction
 * exists but no longer fits (deleted category, changed amount) is an orphan right away. Review answers themselves
 * replay earlier, at the moment their question is re-raised (R-034-7).
 */
@Component
class OverrideReplayer implements OverrideReapplier {

    private static final Logger log = LoggerFactory.getLogger(OverrideReplayer.class);

    /** Edits that can be moved to another transaction by an orphan's {@code REAPPLY} answer. */
    private static final Set<String> REAPPLICABLE = Set.of("NOTE", "HIDE", "KIND", "CATEGORY", "SPLIT");

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final TransactionStore store;
    private final ReviewService review;
    private final OverrideAppliers appliers;
    private final JdbcOverrideService overrides;

    OverrideReplayer(JdbcTemplate jdbc, JsonMapper json, TransactionStore store, ReviewService review,
                     OverrideAppliers appliers, JdbcOverrideService overrides) {
        this.jdbc = jdbc;
        this.json = json;
        this.store = store;
        this.review = review;
        this.appliers = appliers;
        this.overrides = overrides;
    }

    @EventListener
    @SuppressWarnings("unchecked")
    void on(ReprocessingCompleted event) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                        SELECT id, anchor_raw_message_id, field, value::text AS value FROM user_override
                        WHERE revoked_at IS NULL AND anchor_raw_message_id IS NOT NULL
                          AND field NOT IN ('REVIEW_ANSWER', 'INSTALMENT_STATUS')
                          AND (CAST(? AS TEXT) IS NULL OR anchor_raw_message_id = CAST(? AS TEXT))
                        ORDER BY created_at, id""",
                event.rawMessageId(), event.rawMessageId());
        int applied = 0;
        int orphans = 0;
        for (Map<String, Object> o : rows) {
            String field = (String) o.get("field");
            if (!OverrideAppliers.APPLIED_FIELDS.contains(field)) {
                continue; // its spec is not built yet; kept untouched until then
            }
            UUID overrideId = (UUID) o.get("id");
            String anchor = (String) o.get("anchor_raw_message_id");
            Outcome outcome = appliers.apply(field, anchor, json.readValue((String) o.get("value"), Map.class));
            if (outcome.applied()) {
                jdbc.update("UPDATE user_override SET last_replayed_at = now() WHERE id = ?", overrideId);
                applied++;
            } else if ((event.all() || !OverrideAppliers.NO_TRANSACTION.equals(outcome.orphanReason()))
                    && review.openOrphan(overrideId, anchor, field, null, outcome.orphanReason())) {
                orphans++; // a single reprocess may legitimately leave the anchor's transaction elsewhere
            }
        }
        if (event.all()) {
            orphans += review.flagUnreplayedAnswers(event.startedAt());
        }
        log.info("event=overrides_replayed scope={} applied={} orphans={}", event.all() ? "all" : "message", applied,
                orphans);
    }

    /** R-034-8 {@code REAPPLY}: the orphaned edit moves to {@code transactionId}'s anchor and is applied now. */
    @Override
    @SuppressWarnings("unchecked")
    public void reapply(UUID overrideId, UUID transactionId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT field, value::text AS value FROM user_override WHERE id = ? AND revoked_at IS NULL", overrideId);
        if (rows.isEmpty()) {
            throw invalid("that edit was already withdrawn");
        }
        String field = (String) rows.getFirst().get("field");
        if (!REAPPLICABLE.contains(field)) {
            throw invalid(field + " cannot be moved to another transaction; redo it there instead");
        }
        String anchor = store.anchorRawMessageId(transactionId)
                .orElseThrow(() -> invalid("transaction " + transactionId + " has no source message"));
        Map<String, Object> value = json.readValue((String) rows.getFirst().get("value"), Map.class);
        jdbc.update("UPDATE user_override SET revoked_at = now() WHERE id = ?", overrideId);
        overrides.recordOn(anchor, transactionId, Field.valueOf(field), value);
        Outcome outcome = appliers.apply(field, anchor, value);
        if (!outcome.applied()) {
            throw invalid("the edit does not fit that transaction: " + outcome.orphanReason());
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RESOLUTION", detail);
    }
}
