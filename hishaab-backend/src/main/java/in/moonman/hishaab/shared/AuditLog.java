package in.moonman.hishaab.shared;

import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * R-034-5: append-only trail of every change you make. Written inside the change's own transaction, so a change
 * that rolls back leaves no audit row. Never put message bodies or tokens in {@code before}/{@code after} (H-6).
 */
@Component
public class AuditLog {

    public static final String USER = "user";

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public AuditLog(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void record(String actor, String entity, Object entityId, String action, Map<String, ?> before,
                       Map<String, ?> after) {
        jdbc.update("INSERT INTO audit_log (id, actor, entity, entity_id, action, before, after) "
                        + "VALUES (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb)",
                Ids.newId(), actor, entity, entityId == null ? null : entityId.toString(), action,
                before == null ? null : json.writeValueAsString(before),
                after == null ? null : json.writeValueAsString(after));
    }

    /** Shorthand for a change you made, with only the new state. */
    public void user(String entity, Object entityId, String action, Map<String, ?> after) {
        record(USER, entity, entityId, action, null, after);
    }
}
