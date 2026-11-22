package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.match.OverrideService;
import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.AuditLog;
import in.moonman.hishaab.shared.Ids;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
class JdbcOverrideService implements OverrideService {

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final TransactionStore store;
    private final AuditLog audit;

    JdbcOverrideService(JdbcTemplate jdbc, JsonMapper json, TransactionStore store, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.store = store;
        this.audit = audit;
    }

    @Override
    @Transactional
    public UUID record(UUID transactionId, Field field, Map<String, Object> value) {
        return recordOn(anchor(transactionId), transactionId, field, value);
    }

    /**
     * Like {@link #record} but on an explicit anchor message (UNMERGE is anchored on the first message moved out,
     * so separate unmerges of one transaction do not replace each other).
     */
    UUID recordOn(String anchor, UUID transactionId, Field field, Map<String, Object> value) {
        revokeActive(anchor, field);
        UUID id = Ids.newId();
        jdbc.update("""
                        INSERT INTO user_override (id, anchor_raw_message_id, field, value, last_replayed_at)
                        VALUES (?, ?, ?, ?::jsonb, now())""",
                id, anchor, field.name(), json.writeValueAsString(value));
        audit.user("transaction", transactionId, "OVERRIDE_" + field.name(), value);
        return id;
    }

    @Override
    @Transactional
    public int revoke(UUID transactionId, Field field) {
        int n = revokeActive(anchor(transactionId), field);
        if (n > 0) {
            audit.user("transaction", transactionId, "OVERRIDE_" + field.name() + "_REVOKED", Map.of());
        }
        return n;
    }

    private int revokeActive(String anchor, Field field) {
        return jdbc.update("""
                UPDATE user_override SET revoked_at = now()
                WHERE anchor_raw_message_id = ? AND field = ? AND revoked_at IS NULL""", anchor, field.name());
    }

    private String anchor(UUID transactionId) {
        return store.anchorRawMessageId(transactionId).orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                "NO_ANCHOR", "transaction " + transactionId + " has no source message to anchor the change on"));
    }
}
