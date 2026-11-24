package in.moonman.hishaab.report.internal;

import in.moonman.hishaab.mail.MailScan;
import in.moonman.hishaab.mail.MailScan.SourceMode;
import in.moonman.hishaab.report.ScanService.Instalments;
import in.moonman.hishaab.report.ScanService.Investments;
import in.moonman.hishaab.report.ScanService.Report;
import in.moonman.hishaab.report.ScanService.ScanRunPage;
import in.moonman.hishaab.report.ScanService.ScanRunView;
import in.moonman.hishaab.report.ScanService.Status;
import in.moonman.hishaab.report.ScanService.Step;
import in.moonman.hishaab.report.ScanService.Trigger;
import in.moonman.hishaab.shared.Cursor;
import in.moonman.hishaab.shared.Ids;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** SQL for SPEC-036. Times come from the database clock, the one that stamps {@code ingested_at}. */
@Repository
class ScanStore {

    record Window(Instant from, Instant to) {
    }

    record Counts(int smsIn, int emailsIn, int txnsCreated, int txnsMerged, int reviewOpened, int messageErrors) {
    }

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    ScanStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    UUID insert(Trigger trigger, Status status) {
        UUID id = Ids.newId();
        jdbc.update("INSERT INTO scan_run (id, trigger, status) VALUES (?, ?, ?)", id, trigger.name(), status.name());
        return id;
    }

    boolean hasRecentQueued() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM scan_run WHERE status = 'QUEUED' "
                + "AND started_at > now() - interval '1 minute')", Boolean.class));
    }

    /** Called while holding the scan lock: any other RUNNING row belongs to a process that died. */
    void failInterrupted() {
        jdbc.update("""
                UPDATE scan_run SET status = 'FAILED', finished_at = now()
                WHERE status = 'RUNNING' OR (status = 'QUEUED' AND started_at < now() - interval '1 hour')""");
    }

    void fail(UUID id) {
        jdbc.update("UPDATE scan_run SET status = 'FAILED', finished_at = now() WHERE id = ?", id);
    }

    void begin(UUID id, MailScan.State mail) {
        jdbc.update("UPDATE scan_run SET status = 'RUNNING', started_at = now(), source_mode = ?, mail_status = ? WHERE id = ?",
                mail.mode().name(), mail.mode() == SourceMode.SMS_ONLY ? null : mail.status().name(), id);
    }

    /** From the end of the last finished run (or a day ago) until now. */
    Window window() {
        return jdbc.queryForObject("""
                SELECT COALESCE((SELECT max(window_to) FROM scan_run WHERE status IN ('SUCCESS', 'PARTIAL')),
                                now() - interval '24 hours') AS f, now() AS t""",
                (rs, n) -> new Window(instant(rs, "f"), instant(rs, "t")));
    }

    /**
     * By when messages arrived, not when rows were derived: a rebuild re-creates every transaction but must not
     * report them as new.
     */
    Counts counts(Window w) {
        OffsetDateTime f = utc(w.from());
        OffsetDateTime t = utc(w.to());
        return jdbc.queryForObject("""
                WITH ev AS (
                  SELECT e.transaction_id, r.ingested_at > ? AND r.ingested_at <= ? AS fresh,
                         row_number() OVER (PARTITION BY e.transaction_id ORDER BY r.received_at, r.id) AS n
                  FROM transaction_evidence e JOIN parsed_record p ON p.id = e.parsed_record_id
                  JOIN raw_message r ON r.id = p.raw_message_id)
                SELECT
                  (SELECT count(*) FROM raw_message WHERE source = 'SMS' AND ingested_at > ? AND ingested_at <= ?) AS sms,
                  (SELECT count(*) FROM raw_message WHERE source = 'EMAIL' AND ingested_at > ? AND ingested_at <= ?) AS mail,
                  (SELECT count(*) FROM raw_message WHERE status = 'ERROR' AND ingested_at > ? AND ingested_at <= ?) AS errors,
                  (SELECT count(*) FROM (SELECT transaction_id FROM ev GROUP BY 1 HAVING bool_and(fresh)) x) AS created,
                  (SELECT count(DISTINCT transaction_id) FROM ev WHERE fresh AND n > 1) AS merged,
                  (SELECT count(*) FROM review_item WHERE created_at > ? AND created_at <= ?) AS review""",
                (rs, n) -> new Counts(rs.getInt("sms"), rs.getInt("mail"), rs.getInt("created"), rs.getInt("merged"),
                        rs.getInt("review"), rs.getInt("errors")),
                f, t, f, t, f, t, f, t, f, t);
    }

    /**
     * Confirmed = the first message proving the instalment arrived in the window. Missed in the run = the day after
     * due date + grace lies in (the window's first day, {@code today}].
     */
    Investments investments(Window w, LocalDate fromDay, LocalDate today) {
        OffsetDateTime f = utc(w.from());
        OffsetDateTime t = utc(w.to());
        Instalments confirmed = jdbc.queryForObject("""
                SELECT count(*) AS n, COALESCE(sum(COALESCE(debit, expected_paise)), 0) AS total FROM (
                  SELECT i.id, i.expected_paise, min(COALESCE(r.ingested_at, tr.at)) AS at, max(x.amount_paise) AS debit
                  FROM instalment i JOIN instalment_evidence e ON e.instalment_id = i.id AND e.kind <> 'FAILED_DEBIT'
                  LEFT JOIN raw_message r ON r.id = e.raw_message_id
                  LEFT JOIN transaction x ON x.id = e.transaction_id
                  LEFT JOIN LATERAL (
                    SELECT min(m.ingested_at) AS at FROM transaction_evidence te
                    JOIN parsed_record p ON p.id = te.parsed_record_id JOIN raw_message m ON m.id = p.raw_message_id
                    WHERE te.transaction_id = e.transaction_id) tr ON true
                  WHERE i.status = 'CONFIRMED' GROUP BY i.id) c
                WHERE c.at > ? AND c.at <= ?""", ScanStore::instalments, f, t);
        Instalments upcoming = jdbc.queryForObject("""
                SELECT count(*) AS n, COALESCE(sum(i.expected_paise), 0) AS total
                FROM instalment i JOIN investment v ON v.id = i.investment_id
                WHERE v.active AND i.status = 'SCHEDULED' AND i.due_date BETWEEN ? AND ?""",
                ScanStore::instalments, today, today.plusDays(7));
        Instalments missed = jdbc.queryForObject("""
                SELECT count(*) AS n, COALESCE(sum(i.expected_paise), 0) AS total
                FROM instalment i JOIN investment v ON v.id = i.investment_id
                WHERE i.status = 'MISSED' AND i.due_date + v.grace_days + 1 > ? AND i.due_date + v.grace_days + 1 <= ?""",
                ScanStore::instalments, fromDay, today);
        int open = jdbc.queryForObject("SELECT count(*) FROM instalment WHERE status = 'MISSED'", Integer.class);
        return new Investments(confirmed, upcoming, missed, open);
    }

    void finish(UUID id, Status status, Window w, Counts c, int errors, List<Step> steps, Report report) {
        jdbc.update("""
                UPDATE scan_run SET status = ?, finished_at = now(), window_from = ?, window_to = ?, sms_in = ?,
                       emails_in = ?, txns_created = ?, txns_merged = ?, review_opened = ?, errors = ?,
                       steps = ?::jsonb, report = ?::jsonb WHERE id = ?""",
                status.name(), utc(w.from()), utc(w.to()), c.smsIn(), c.emailsIn(), c.txnsCreated(), c.txnsMerged(),
                c.reviewOpened(), errors, json.writeValueAsString(steps),
                report == null ? null : json.writeValueAsString(report), id);
    }

    Optional<ScanRunView> find(UUID id) {
        return jdbc.query("SELECT * FROM scan_run WHERE id = ?", this::view, id).stream().findFirst();
    }

    Optional<ScanRunView> latest() {
        return jdbc.query("SELECT * FROM scan_run ORDER BY started_at DESC, id DESC LIMIT 1", this::view).stream().findFirst();
    }

    ScanRunPage list(int limit, String cursor) {
        List<Object> args = new ArrayList<>();
        String where = "";
        if (cursor != null && !cursor.isBlank()) {
            Cursor c = Cursor.decode(cursor);
            try {
                args.add(utc(Instant.parse(c.sortKey())));
                args.add(UUID.fromString(c.id()));
            } catch (DateTimeParseException | IllegalArgumentException e) {
                throw new Cursor.InvalidCursorException();
            }
            where = " WHERE (started_at, id) < (?, ?)";
        }
        args.add(limit + 1);
        List<ScanRunView> rows = jdbc.query("SELECT * FROM scan_run" + where + " ORDER BY started_at DESC, id DESC LIMIT ?",
                this::view, args.toArray());
        if (rows.size() <= limit) {
            return new ScanRunPage(rows, null);
        }
        ScanRunView last = rows.get(limit - 1);
        return new ScanRunPage(rows.subList(0, limit), new Cursor(last.startedAt().toString(), last.id().toString()).encode());
    }

    private ScanRunView view(ResultSet rs, int n) throws SQLException {
        String mode = rs.getString("source_mode");
        String report = rs.getString("report");
        return new ScanRunView(rs.getObject("id", UUID.class), Trigger.valueOf(rs.getString("trigger")),
                Status.valueOf(rs.getString("status")), mode == null ? null : SourceMode.valueOf(mode),
                rs.getString("mail_status"), instant(rs, "started_at"), instant(rs, "finished_at"),
                instant(rs, "window_from"), instant(rs, "window_to"), rs.getInt("sms_in"), rs.getInt("emails_in"),
                rs.getInt("txns_created"), rs.getInt("txns_merged"), rs.getInt("review_opened"), rs.getInt("errors"),
                json.readValue(rs.getString("steps"), new TypeReference<List<Step>>() { }),
                report == null ? null : json.readValue(report, Report.class));
    }

    private static Instalments instalments(ResultSet rs, int n) throws SQLException {
        return new Instalments(rs.getInt("n"), rs.getLong("total"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static OffsetDateTime utc(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
