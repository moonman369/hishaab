package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.ingest.ReprocessingCompleted;
import in.moonman.hishaab.match.TransactionUpdated;
import in.moonman.hishaab.review.ReviewService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-034 (R-034-3/4): after a reprocess, re-applies your field edits in {@code created_at} order to whatever
 * transaction now holds each anchor's evidence. After a full rebuild, edits with no transaction left — and review
 * answers whose question never came back — become {@code ORPHAN_OVERRIDE} questions. Review answers themselves
 * replay earlier, at the moment their question is re-raised (R-034-7).
 */
@Component
class OverrideReplayer {

    private static final Logger log = LoggerFactory.getLogger(OverrideReplayer.class);

    /** Fields with an applier today. MERGE_WITH / SPLIT / MANUAL_FIELDS arrive with SPEC-042. */
    static final Set<String> APPLIED_FIELDS = Set.of("NOTE", "HIDE", "KIND", "CATEGORY");

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final TransactionStore store;
    private final ReviewService review;
    private final ApplicationEventPublisher events;

    OverrideReplayer(JdbcTemplate jdbc, JsonMapper json, TransactionStore store, ReviewService review,
                     ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.json = json;
        this.store = store;
        this.review = review;
        this.events = events;
    }

    @EventListener
    @SuppressWarnings("unchecked")
    void on(ReprocessingCompleted event) {
        List<Map<String, Object>> overrides = jdbc.queryForList("""
                        SELECT id, anchor_raw_message_id, field, value::text AS value FROM user_override
                        WHERE revoked_at IS NULL AND anchor_raw_message_id IS NOT NULL
                          AND field NOT IN ('REVIEW_ANSWER', 'INSTALMENT_STATUS')
                          AND (CAST(? AS TEXT) IS NULL OR anchor_raw_message_id = CAST(? AS TEXT))
                        ORDER BY created_at, id""",
                event.rawMessageId(), event.rawMessageId());
        int applied = 0;
        int orphans = 0;
        for (Map<String, Object> o : overrides) {
            String field = (String) o.get("field");
            if (!APPLIED_FIELDS.contains(field)) {
                continue; // its spec is not built yet; kept untouched until then
            }
            UUID overrideId = (UUID) o.get("id");
            String anchor = (String) o.get("anchor_raw_message_id");
            Optional<UUID> txn = store.transactionWithEvidenceFrom(anchor);
            if (txn.isEmpty()) {
                if (event.all() && review.openOrphan(overrideId, anchor, field, null, "NO_TRANSACTION_FOR_ANCHOR")) {
                    orphans++;
                }
                continue;
            }
            Map<String, Object> value = json.readValue((String) o.get("value"), Map.class);
            if ("CATEGORY".equals(field) && !categoryExists(value.get("categoryId"))) {
                // deleting a category moves edits to its replacement (SPEC-043), so this is a dangling value
                review.openOrphan(overrideId, anchor, field, String.valueOf(value.get("categoryId")), "CATEGORY_NOT_FOUND");
                continue;
            }
            switch (field) {
                case "NOTE" -> store.setNote(txn.get(), value.get("note") == null ? null : value.get("note").toString());
                case "HIDE" -> store.setStatus(txn.get(), Boolean.TRUE.equals(value.get("hidden")) ? "HIDDEN" : "CONFIRMED");
                case "KIND" -> store.setKindByUser(txn.get(), String.valueOf(value.get("kind")));
                case "CATEGORY" -> jdbc.update("""
                        UPDATE transaction SET category_id = ?, category_source = 'USER', ai_confidence = NULL,
                               ai_model_version = NULL, updated_at = now()
                        WHERE id = ?""", UUID.fromString(value.get("categoryId").toString()), txn.get());
                default -> { }
            }
            jdbc.update("UPDATE user_override SET last_replayed_at = now() WHERE id = ?", overrideId);
            events.publishEvent(new TransactionUpdated(txn.get()));
            applied++;
        }
        if (event.all()) {
            orphans += review.flagUnreplayedAnswers(event.startedAt());
        }
        log.info("event=overrides_replayed scope={} applied={} orphans={}", event.all() ? "all" : "message", applied,
                orphans);
    }

    private boolean categoryExists(Object categoryId) {
        if (categoryId == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM category WHERE id = ?)",
                    Boolean.class, UUID.fromString(categoryId.toString())));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
