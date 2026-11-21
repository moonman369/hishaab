package in.moonman.hishaab.review.internal;

import in.moonman.hishaab.review.ReviewEvents.ReviewOpened;
import in.moonman.hishaab.review.ReviewEvents.ReviewStatusChanged;
import in.moonman.hishaab.review.ReviewResolver;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.AuditLog;
import in.moonman.hishaab.shared.Ids;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
class JdbcReviewService implements ReviewService {

    private static final Logger log = LoggerFactory.getLogger(JdbcReviewService.class);
    private static final String COLUMNS = "id, type, status, payload::text AS payload, resolution::text AS resolution, "
            + "dedup_key, raw_message_id, transaction_id, created_at, resolved_at";

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;
    private final ObjectProvider<ReviewResolver> resolvers; // lazy: resolvers depend on this service
    private final AuditLog audit;

    JdbcReviewService(JdbcTemplate jdbc, JsonMapper json, ApplicationEventPublisher events,
                      ObjectProvider<ReviewResolver> resolvers, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.events = events;
        this.resolvers = resolvers;
        this.audit = audit;
    }

    // ---- opening and derived-data cleanup (SPEC-015/031) -------------------------------------------------

    @Override
    @Transactional
    public boolean open(OpenReview r) {
        UUID id = Ids.newId();
        int rows = jdbc.update("""
                        INSERT INTO review_item (id, type, status, payload, dedup_key, raw_message_id, transaction_id)
                        VALUES (?, ?, 'OPEN', ?::jsonb, ?, ?, ?)
                        ON CONFLICT (dedup_key) DO NOTHING""",
                id, r.type().name(), json.writeValueAsString(r.payload()), r.dedupKey(), r.rawMessageId(),
                r.transactionId());
        if (rows == 1) {
            log.info("event=review_opened type={} dedupKey={}", r.type(), r.dedupKey());
            events.publishEvent(new ReviewOpened(id, r.type()));
            return true;
        }
        replayIfAnswered(r);
        return false;
    }

    /**
     * R-034-7: the pipeline re-raised a question you already answered (after a rebuild or reprocess). Apply your
     * stored answer to the fresh payload. If it no longer fits, the question is reopened with the fresh payload and
     * your previous answer attached, and the old override is revoked — you are simply asked again.
     */
    @SuppressWarnings("unchecked")
    private void replayIfAnswered(OpenReview r) {
        List<ReviewItemView> existing = jdbc.query("SELECT " + COLUMNS + " FROM review_item WHERE dedup_key = ? "
                + "FOR UPDATE", this::view, r.dedupKey());
        if (existing.isEmpty() || existing.getFirst().status() != ReviewStatus.RESOLVED) {
            return; // open: still waiting; dismissed: you chose not to answer; auto-closed: settled by data
        }
        ReviewItemView old = existing.getFirst();
        List<Map<String, Object>> overrides = jdbc.queryForList("""
                SELECT id, value::text AS value FROM user_override
                WHERE review_item_id = ? AND field = 'REVIEW_ANSWER' AND revoked_at IS NULL
                ORDER BY created_at DESC LIMIT 1""", old.id());
        if (overrides.isEmpty()) {
            // Answered once, but that answer was withdrawn (e.g. dropped as an orphan): ask again, never stay silent.
            if (resolverFor(old.type()).map(ReviewResolver::storesOverride).orElse(false)) {
                jdbc.update("UPDATE review_item SET payload = ?::jsonb, raw_message_id = ?, transaction_id = ? WHERE id = ?",
                        json.writeValueAsString(r.payload()), r.rawMessageId(), r.transactionId(), old.id());
                reopenWithoutAnswer(get(old.id()), "ANSWER_WITHDRAWN");
            }
            return;
        }
        UUID overrideId = (UUID) overrides.getFirst().get("id");
        Map<String, Object> stored = json.readValue((String) overrides.getFirst().get("value"), Map.class);
        Map<String, Object> storedResolution = (Map<String, Object>) stored.get("resolution");

        jdbc.update("UPDATE review_item SET payload = ?::jsonb, raw_message_id = ?, transaction_id = ? WHERE id = ?",
                json.writeValueAsString(r.payload()), r.rawMessageId(), r.transactionId(), old.id());
        ReviewItemView item = get(old.id());

        Optional<ReviewResolver> resolver = resolverFor(item.type());
        Optional<Map<String, Object>> resolution = resolver.flatMap(x -> x.resolutionFromOverride(item, storedResolution));
        String failure = resolver.isEmpty() ? "NO_RESOLVER" : resolution.isEmpty() ? "NO_LONGER_FITS" : null;
        if (failure == null) {
            try {
                resolver.get().validate(item, resolution.get());
            } catch (ApiException e) {
                failure = e.code();
            }
        }
        if (failure != null) {
            askAgain(item, overrideId, storedResolution, failure);
            return;
        }
        resolver.get().apply(item, resolution.get());
        jdbc.update("UPDATE review_item SET resolution = ?::jsonb WHERE id = ?",
                json.writeValueAsString(resolution.get()), item.id());
        jdbc.update("UPDATE user_override SET last_replayed_at = now() WHERE id = ?", overrideId);
        log.info("event=review_answer_replayed type={} id={}", item.type(), item.id());
    }

    private void reopenWithoutAnswer(ReviewItemView item, String reason) {
        jdbc.update("UPDATE review_item SET status = 'OPEN', resolution = NULL, resolved_at = NULL WHERE id = ?", item.id());
        audit.record("system", "review_item", item.id(), "ASKED_AGAIN", null, Map.of("reason", reason));
        events.publishEvent(new ReviewStatusChanged(item.id(), item.type(), ReviewStatus.OPEN));
    }

    private void askAgain(ReviewItemView item, UUID overrideId, Map<String, Object> previous, String reason) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>(item.payload());
        payload.put("previousAnswer", previous);
        payload.put("previousAnswerProblem", reason);
        jdbc.update("""
                        UPDATE review_item SET status = 'OPEN', payload = ?::jsonb, resolution = NULL, resolved_at = NULL
                        WHERE id = ?""", json.writeValueAsString(payload), item.id());
        jdbc.update("UPDATE user_override SET revoked_at = now() WHERE id = ?", overrideId);
        audit.record("system", "review_item", item.id(), "ANSWER_NO_LONGER_FITS", Map.of("answer", previous),
                Map.of("reason", reason));
        events.publishEvent(new ReviewStatusChanged(item.id(), item.type(), ReviewStatus.OPEN));
        log.info("event=review_answer_no_longer_fits type={} id={} reason={}", item.type(), item.id(), reason);
    }

    @Override
    @Transactional
    public int flagUnreplayedAnswers(java.time.Instant rebuildStartedAt) {
        List<Map<String, Object>> stale = jdbc.queryForList("""
                SELECT o.id, o.anchor_raw_message_id, o.value::text AS value FROM user_override o
                WHERE o.field = 'REVIEW_ANSWER' AND o.revoked_at IS NULL AND o.created_at < ?
                  AND (o.last_replayed_at IS NULL OR o.last_replayed_at < ?)
                  AND COALESCE(o.value #>> '{resolution,permanent}', 'false') <> 'true'""",
                utc(rebuildStartedAt), utc(rebuildStartedAt));
        int flagged = 0;
        for (Map<String, Object> o : stale) {
            Map<?, ?> value = json.readValue((String) o.get("value"), Map.class);
            if (openOrphan((UUID) o.get("id"), (String) o.get("anchor_raw_message_id"), "REVIEW_ANSWER",
                    String.valueOf(value.get("reviewType")), "QUESTION_NOT_RAISED_AFTER_REBUILD")) {
                flagged++;
            }
        }
        return flagged;
    }

    @Override
    @Transactional
    public boolean reopenIfClosedBefore(String dedupKey, java.time.Instant closedBefore, Map<String, Object> payload) {
        List<ReviewItemView> items = jdbc.query("SELECT " + COLUMNS + " FROM review_item WHERE dedup_key = ? "
                + "AND (status = 'AUTO_CLOSED' OR status IN ('RESOLVED', 'DISMISSED') AND resolved_at < ?) FOR UPDATE", this::view, dedupKey,
                utc(closedBefore));
        if (items.isEmpty()) {
            return false;
        }
        ReviewItemView item = items.getFirst();
        jdbc.update("UPDATE review_item SET payload = ?::jsonb WHERE id = ?", json.writeValueAsString(payload), item.id());
        reopenWithoutAnswer(item, "STILL_TRUE");
        log.info("event=review_reopened type={} dedupKey={}", item.type(), dedupKey);
        return true;
    }

    @Override
    @Transactional
    public boolean openOrphan(UUID overrideId, String anchorRawMessageId, String field, String detail, String reason) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("overrideId", overrideId.toString());
        payload.put("field", field);
        payload.put("detail", detail);
        payload.put("reason", reason);
        return open(new OpenReview(ReviewType.ORPHAN_OVERRIDE, "ORPHAN_OVERRIDE:" + overrideId, payload,
                anchorRawMessageId, null));
    }

    @Override
    @Transactional(readOnly = true)
    public long openCount(ReviewType type) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM review_item WHERE status = 'OPEN' AND type = ?", Long.class,
                type.name());
        return n == null ? 0 : n;
    }

    private static OffsetDateTime utc(java.time.Instant i) {
        return OffsetDateTime.ofInstant(i, java.time.ZoneOffset.UTC);
    }

    @Override
    @Transactional
    public int deleteOpenForRawMessage(String rawMessageId) {
        return jdbc.update("DELETE FROM review_item WHERE status = 'OPEN' AND raw_message_id = ?", rawMessageId);
    }

    @Override
    @Transactional
    public int deleteOpenForAllRawMessages() {
        return jdbc.update("DELETE FROM review_item WHERE status = 'OPEN' AND raw_message_id IS NOT NULL");
    }

    @Override
    @Transactional
    public int deleteOpenForTransaction(UUID transactionId) {
        return jdbc.update("DELETE FROM review_item WHERE status = 'OPEN' AND transaction_id = ?", transactionId);
    }

    @Override
    @Transactional
    public int deleteOpenForTransaction(UUID transactionId, UUID keepItemId) {
        return jdbc.update("DELETE FROM review_item WHERE status = 'OPEN' AND transaction_id = ? AND id <> ?",
                transactionId, keepItemId);
    }

    @Override
    @Transactional(readOnly = true)
    public long openCountForTransaction(UUID transactionId, UUID exceptItemId) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM review_item WHERE status = 'OPEN' AND transaction_id = ? "
                + "AND id <> ?", Long.class, transactionId, exceptItemId);
        return n == null ? 0 : n;
    }

    @Override
    @Transactional
    public int deleteOpenForAllTransactions() {
        return jdbc.update("DELETE FROM review_item WHERE status = 'OPEN' AND transaction_id IS NOT NULL");
    }

    @Override
    @Transactional
    public boolean autoClose(String dedupKey) {
        List<ReviewItemView> items = jdbc.query("SELECT " + COLUMNS + " FROM review_item WHERE dedup_key = ? "
                + "AND status = 'OPEN' FOR UPDATE", this::view, dedupKey);
        if (items.isEmpty()) {
            return false;
        }
        ReviewItemView item = items.getFirst();
        setStatus(item, ReviewStatus.AUTO_CLOSED, null);
        log.info("event=review_auto_closed dedupKey={}", dedupKey);
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public List<OpenItem> findOpen(ReviewType type) {
        return jdbc.query("SELECT " + COLUMNS + " FROM review_item WHERE status = 'OPEN' AND type = ? "
                        + "ORDER BY created_at, id",
                (rs, n) -> {
                    ReviewItemView v = view(rs, n);
                    return new OpenItem(v.id(), v.type(), rs.getString("dedup_key"), v.payload(), v.rawMessageId(),
                            v.transactionId());
                }, type.name());
    }

    // ---- the queue (SPEC-033) -----------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public List<ReviewItemView> list(ReviewStatus status, ReviewType type, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM review_item WHERE true");
        List<Object> args = new ArrayList<>();
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status.name());
        }
        if (type != null) {
            sql.append(" AND type = ?");
            args.add(type.name());
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), this::view, args.toArray());
    }

    @Override
    @Transactional(readOnly = true)
    public ReviewItemView get(UUID id) {
        return find(id, false).orElseThrow(() -> notFound(id));
    }

    @Override
    @Transactional(readOnly = true)
    public long openCount() {
        Long n = jdbc.queryForObject("SELECT count(*) FROM review_item WHERE status = 'OPEN'", Long.class);
        return n == null ? 0 : n;
    }

    @Override
    @Transactional
    public ReviewItemView resolve(UUID id, Map<String, Object> resolution) {
        ReviewItemView item = find(id, true).orElseThrow(() -> notFound(id));
        requireOpen(item);
        if (resolution == null || resolution.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RESOLUTION", "resolution is required");
        }
        ReviewResolver resolver = resolverFor(item.type()).orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST,
                "RESOLUTION_NOT_SUPPORTED", item.type() + " items cannot be answered yet; dismiss them instead"));
        resolver.validate(item, resolution);
        Map<String, Object> overrideValue = resolver.overrideValue(item, resolution); // before apply: ids still valid
        resolver.apply(item, resolution);
        setStatus(item, ReviewStatus.RESOLVED, resolution);
        if (resolver.storesOverride()) {
            writeOverride(item, overrideValue);
        }
        audit.user("review_item", id, "RESOLVE", Map.of("type", item.type().name(), "resolution", resolution));
        log.info("event=review_resolved type={} id={}", item.type(), id);
        return get(id);
    }

    @Override
    @Transactional
    public ReviewItemView dismiss(UUID id) {
        ReviewItemView item = find(id, true).orElseThrow(() -> notFound(id));
        requireOpen(item);
        setStatus(item, ReviewStatus.DISMISSED, null);
        audit.user("review_item", id, "DISMISS", Map.of("type", item.type().name()));
        return get(id);
    }

    @Override
    @Transactional
    public ReviewItemView reopen(UUID id) {
        ReviewItemView item = find(id, true).orElseThrow(() -> notFound(id));
        switch (item.status()) {
            case OPEN -> throw new ApiException(HttpStatus.CONFLICT, "REVIEW_ALREADY_OPEN", "item is already open");
            case AUTO_CLOSED -> throw new ApiException(HttpStatus.CONFLICT, "UNDO_NOT_SUPPORTED",
                    "auto-closed items were settled by later data");
            case RESOLVED -> {
                ReviewResolver resolver = resolverFor(item.type()).filter(r -> r.canUndo(item))
                        .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "UNDO_NOT_SUPPORTED",
                                "this answer cannot be undone"));
                resolver.undo(item);
                jdbc.update("UPDATE user_override SET revoked_at = now() WHERE review_item_id = ? AND revoked_at IS NULL",
                        id);
            }
            case DISMISSED -> { }
        }
        jdbc.update("UPDATE review_item SET status = 'OPEN', resolution = NULL, resolved_at = NULL WHERE id = ?", id);
        events.publishEvent(new ReviewStatusChanged(id, item.type(), ReviewStatus.OPEN));
        audit.user("review_item", id, "REOPEN", Map.of("type", item.type().name()));
        return get(id);
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    /**
     * R-033-1: the answer as a {@code REVIEW_ANSWER} user override, anchored on the raw message that raised the
     * question and keyed by the (stable) dedup key, so SPEC-034's rebuild can replay it.
     */
    private void writeOverride(ReviewItemView item, Map<String, Object> value) {
        if (item.rawMessageId() == null) {
            log.warn("event=override_skipped reason=no_anchor reviewItemId={} type={}", item.id(), item.type());
            return;
        }
        String dedupKey = jdbc.queryForObject("SELECT dedup_key FROM review_item WHERE id = ?", String.class, item.id());
        Map<String, Object> stored = new java.util.LinkedHashMap<>();
        stored.put("reviewType", item.type().name());
        stored.put("dedupKey", dedupKey);
        stored.put("resolution", value);
        jdbc.update("""
                        INSERT INTO user_override (id, anchor_raw_message_id, field, value, review_item_id)
                        VALUES (?, ?, 'REVIEW_ANSWER', ?::jsonb, ?)""",
                Ids.newId(), item.rawMessageId(), json.writeValueAsString(stored), item.id());
    }

    private Optional<ReviewResolver> resolverFor(ReviewType type) {
        return resolvers.orderedStream().filter(r -> r.type() == type).findFirst();
    }

    private void setStatus(ReviewItemView item, ReviewStatus status, Map<String, Object> resolution) {
        jdbc.update("UPDATE review_item SET status = ?, resolution = ?::jsonb, resolved_at = now() WHERE id = ?",
                status.name(), resolution == null ? null : json.writeValueAsString(resolution), item.id());
        events.publishEvent(new ReviewStatusChanged(item.id(), item.type(), status));
    }

    private Optional<ReviewItemView> find(UUID id, boolean forUpdate) {
        return jdbc.query("SELECT " + COLUMNS + " FROM review_item WHERE id = ?" + (forUpdate ? " FOR UPDATE" : ""),
                this::view, id).stream().findFirst();
    }

    private static void requireOpen(ReviewItemView item) {
        if (item.status() != ReviewStatus.OPEN) {
            throw new ApiException(HttpStatus.CONFLICT, "REVIEW_NOT_OPEN", "review item is " + item.status());
        }
    }

    private static ApiException notFound(UUID id) {
        return new ApiException(HttpStatus.NOT_FOUND, "REVIEW_NOT_FOUND", "review item " + id + " not found");
    }

    @SuppressWarnings("unchecked")
    private ReviewItemView view(ResultSet rs, int n) throws SQLException {
        String resolution = rs.getString("resolution");
        OffsetDateTime resolvedAt = rs.getObject("resolved_at", OffsetDateTime.class);
        return new ReviewItemView(
                rs.getObject("id", UUID.class),
                ReviewType.valueOf(rs.getString("type")),
                ReviewStatus.valueOf(rs.getString("status")),
                json.readValue(rs.getString("payload"), Map.class),
                resolution == null ? null : json.readValue(resolution, Map.class),
                rs.getString("raw_message_id"),
                rs.getObject("transaction_id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                resolvedAt == null ? null : resolvedAt.toInstant());
    }
}
