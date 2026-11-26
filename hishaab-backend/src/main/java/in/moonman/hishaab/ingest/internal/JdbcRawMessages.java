package in.moonman.hishaab.ingest.internal;

import in.moonman.hishaab.ingest.RawMessages;
import in.moonman.hishaab.shared.Source;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class JdbcRawMessages implements RawMessages {

    private final JdbcTemplate jdbc;

    JdbcRawMessages(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<RawView> find(String rawMessageId) {
        return jdbc.query("SELECT id, source, sender, body, received_at, ingested_at, status, ignore_reason FROM raw_message WHERE id = ?",
                (rs, n) -> new RawView(rs.getString("id"), Source.valueOf(rs.getString("source")), rs.getString("sender"),
                        rs.getString("body"), rs.getObject("received_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("ingested_at", OffsetDateTime.class).toInstant(), rs.getString("status"),
                        rs.getString("ignore_reason")),
                rawMessageId).stream().findFirst();
    }
}
