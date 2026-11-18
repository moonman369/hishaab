package in.moonman.hishaab.review.internal;

import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.shared.Ids;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
class JdbcReviewService implements ReviewService {

    private static final Logger log = LoggerFactory.getLogger(JdbcReviewService.class);

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    JdbcReviewService(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public boolean open(OpenReview r) {
        int rows = jdbc.update("""
                        INSERT INTO review_item (id, type, status, payload, dedup_key, raw_message_id, transaction_id)
                        VALUES (?, ?, 'OPEN', ?::jsonb, ?, ?, ?)
                        ON CONFLICT (dedup_key) DO NOTHING""",
                Ids.newId(), r.type().name(), json.writeValueAsString(r.payload()), r.dedupKey(), r.rawMessageId(),
                r.transactionId());
        if (rows == 1) {
            log.info("event=review_opened type={} dedupKey={}", r.type(), r.dedupKey());
        }
        return rows == 1;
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
    public int deleteOpenForAllTransactions() {
        return jdbc.update("DELETE FROM review_item WHERE status = 'OPEN' AND transaction_id IS NOT NULL");
    }

    @Override
    @Transactional
    public boolean autoClose(String dedupKey) {
        int rows = jdbc.update("""
                UPDATE review_item SET status = 'AUTO_CLOSED', resolved_at = now()
                WHERE dedup_key = ? AND status = 'OPEN'""", dedupKey);
        if (rows == 1) {
            log.info("event=review_auto_closed dedupKey={}", dedupKey);
        }
        return rows == 1;
    }

    @Override
    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public List<OpenItem> findOpen(ReviewType type) {
        return jdbc.query("""
                        SELECT id, type, dedup_key, payload::text AS payload, raw_message_id, transaction_id
                        FROM review_item WHERE status = 'OPEN' AND type = ? ORDER BY created_at, id""",
                (rs, n) -> new OpenItem(rs.getObject("id", UUID.class), ReviewType.valueOf(rs.getString("type")),
                        rs.getString("dedup_key"), json.readValue(rs.getString("payload"), Map.class),
                        rs.getString("raw_message_id"), rs.getObject("transaction_id", UUID.class)),
                type.name());
    }
}
