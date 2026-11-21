package in.moonman.hishaab.invest.internal;

import in.moonman.hishaab.invest.InvestmentService;
import in.moonman.hishaab.invest.internal.ScheduleGenerator.Schedule;
import in.moonman.hishaab.match.AccountService;
import in.moonman.hishaab.settings.SettingsService;
import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.AuditLog;
import in.moonman.hishaab.shared.Ids;
import in.moonman.hishaab.shared.TimeConfig;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
class JdbcInvestmentService implements InvestmentService {

    static final int PREVIEW_COUNT = 6;
    private static final Logger log = LoggerFactory.getLogger(JdbcInvestmentService.class);

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final AccountService accounts;
    private final SettingsService settings;
    private final AuditLog audit;
    private final Clock clock;

    JdbcInvestmentService(JdbcTemplate jdbc, JsonMapper json, AccountService accounts, SettingsService settings,
                          AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.accounts = accounts;
        this.settings = settings;
        this.audit = audit;
        this.clock = clock;
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(TimeConfig.IST));
    }

    // ---- investments --------------------------------------------------------------------------------------

    @Override
    @Transactional
    public Created create(InvestmentInput in) {
        return create(Ids.newId(), in, false);
    }

    /**
     * @param id             fixed id (SPEC-046 derives it from the review item, so a stored answer knows it)
     * @param trackFromStart instalments from {@code start_date} even if it is older than {@code backfill.days}
     *                       (a schedule created from a message must be able to hold that message's instalment)
     */
    Created create(UUID id, InvestmentInput in, boolean trackFromStart) {
        Schedule schedule = new Schedule(in.frequency(), in.intervalN(), in.scheduleDay(), in.startDate(), in.endDate());
        validate(in.name(), in.type(), in.amountPaise(), in.accountId(), schedule, in.matchText(), in.graceDays());
        LocalDate today = today();
        // No instalments for the distant past: an old SIP added today would otherwise be a wall of MISSED items.
        LocalDate recent = today.minusDays(settings.backfillDays());
        LocalDate trackedFrom = trackFromStart || in.startDate().isAfter(recent) ? in.startDate() : recent;
        jdbc.update("""
                        INSERT INTO investment (id, name, type, amount_paise, account_id, frequency, interval_n,
                          schedule_day, start_date, end_date, maturity_date, tracked_from, match_text, grace_days)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)""",
                id, in.name().strip(), in.type().name(), in.amountPaise(), in.accountId(), in.frequency().name(),
                intervalFor(in.frequency(), in.intervalN()), dayFor(in.frequency(), in.scheduleDay(), in.startDate()),
                in.startDate(), in.endDate(), in.maturityDate(), trackedFrom,
                json.writeValueAsString(matchText(in.matchText())), in.graceDays() == null ? 3 : in.graceDays());
        audit.user("investment", id, "CREATE", Map.of("name", in.name().strip(), "amountPaise", in.amountPaise()));
        materialise(id, today);
        markMissed(today);
        log.info("event=investment_created id={} frequency={}", id, in.frequency());
        return new Created(get(id), ScheduleGenerator.next(schedule, today, PREVIEW_COUNT));
    }

    @Override
    public List<LocalDate> preview(InvestmentInput in) {
        Schedule schedule = new Schedule(in.frequency(), in.intervalN(), in.scheduleDay(), in.startDate(), in.endDate());
        ScheduleGenerator.validate(schedule);
        return ScheduleGenerator.next(schedule, today(), PREVIEW_COUNT);
    }

    @Override
    @Transactional(readOnly = true)
    public List<InvestmentView> list(Boolean active) {
        List<Row> rows = active == null
                ? jdbc.query("SELECT * FROM investment ORDER BY created_at, id", this::row)
                : jdbc.query("SELECT * FROM investment WHERE active = ? ORDER BY created_at, id", this::row, active);
        return rows.stream().map(this::view).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public InvestmentView get(UUID id) {
        return view(load(id));
    }

    @Override
    @Transactional
    public InvestmentView update(UUID id, InvestmentPatch p) {
        Row old = load(id);
        String name = p.name() != null ? p.name() : old.name;
        InvestmentType type = p.type() != null ? p.type() : old.type;
        long amount = p.amountPaise() != null ? p.amountPaise() : old.amountPaise;
        UUID accountId = Boolean.TRUE.equals(p.clearAccount()) ? null : p.accountId() != null ? p.accountId() : old.accountId;
        Frequency frequency = p.frequency() != null ? p.frequency() : old.frequency;
        Integer intervalN = p.intervalN() != null ? p.intervalN() : old.intervalN;
        Integer scheduleDay = p.scheduleDay() != null ? p.scheduleDay() : old.scheduleDay;
        LocalDate start = p.startDate() != null ? p.startDate() : old.startDate;
        LocalDate end = Boolean.TRUE.equals(p.clearEndDate()) ? null : p.endDate() != null ? p.endDate() : old.endDate;
        LocalDate maturity = p.maturityDate() != null ? p.maturityDate() : old.maturityDate;
        List<String> matchText = p.matchText() != null ? p.matchText() : old.matchText;
        int grace = p.graceDays() != null ? p.graceDays() : old.graceDays;
        Schedule schedule = new Schedule(frequency, intervalN, scheduleDay, start, end);
        validate(name, type, amount, accountId, schedule, matchText, grace);

        LocalDate trackedFrom = old.trackedFrom.isBefore(start) ? start : old.trackedFrom;
        jdbc.update("""
                        UPDATE investment SET name = ?, type = ?, amount_paise = ?, account_id = ?, frequency = ?,
                          interval_n = ?, schedule_day = ?, start_date = ?, end_date = ?, maturity_date = ?,
                          tracked_from = ?, match_text = ?::jsonb, grace_days = ?, updated_at = now()
                        WHERE id = ?""",
                name.strip(), type.name(), amount, accountId, frequency.name(), intervalFor(frequency, intervalN),
                dayFor(frequency, scheduleDay, start), start, end, maturity, trackedFrom,
                json.writeValueAsString(matchText(matchText)), grace, id);
        audit.user("investment", id, "UPDATE", Map.of("amountPaise", amount, "frequency", frequency.name()));

        boolean scheduleChanged = amount != old.amountPaise || frequency != old.frequency
                || !Objects.equals(intervalN, old.intervalN) || !Objects.equals(scheduleDay, old.scheduleDay)
                || !start.equals(old.startDate) || !Objects.equals(end, old.endDate);
        if (scheduleChanged && old.active) {
            LocalDate today = today();
            deleteFutureAutoScheduled(id, today); // R-045-4: past ones and anything you set keep their values
            materialise(id, today);
            markMissed(today);
        }
        return get(id);
    }

    @Override
    @Transactional
    public InvestmentView deactivate(UUID id) {
        load(id);
        jdbc.update("UPDATE investment SET active = false, updated_at = now() WHERE id = ?", id);
        deleteFutureAutoScheduled(id, today()); // R-045-5
        audit.user("investment", id, "DEACTIVATE", Map.of());
        return get(id);
    }

    // ---- instalments --------------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public List<InstalmentView> instalments(UUID investmentId, LocalDate from, LocalDate to) {
        load(investmentId);
        return jdbc.query(INSTALMENT_SELECT + " WHERE i.investment_id = ? AND i.due_date BETWEEN ? AND ? "
                + "ORDER BY i.due_date", this::instalmentRow, investmentId, from(from), to(to));
    }

    @Override
    @Transactional(readOnly = true)
    public List<InstalmentView> instalments(Set<InstalmentStatus> statuses, LocalDate from, LocalDate to) {
        StringBuilder sql = new StringBuilder(INSTALMENT_SELECT + " WHERE i.due_date BETWEEN ? AND ?");
        List<Object> args = new ArrayList<>(List.of(from(from), to(to)));
        if (statuses != null && !statuses.isEmpty()) {
            sql.append(" AND i.status IN (").append(String.join(",", statuses.stream().map(x -> "?").toList())).append(")");
            statuses.forEach(st -> args.add(st.name()));
        }
        sql.append(" ORDER BY i.due_date, v.name");
        return jdbc.query(sql.toString(), this::instalmentRow, args.toArray());
    }

    @Override
    @Transactional
    public InstalmentView setStatus(UUID instalmentId, InstalmentStatus status, String note) {
        InstalmentView current = instalment(instalmentId);
        if (status == null && note == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "give a status, a note, or revert");
        }
        if (status != null) {
            jdbc.update("UPDATE instalment SET status = ?, status_source = 'USER', updated_at = now() WHERE id = ?",
                    status.name(), instalmentId);
        }
        if (note != null) {
            jdbc.update("UPDATE instalment SET note = ?, updated_at = now() WHERE id = ?", note.strip(), instalmentId);
        }
        Map<String, Object> value = new LinkedHashMap<>();
        if (status != null) {
            value.put("status", status.name());
        } else if ("USER".equals(current.statusSource())) {
            value.put("status", current.status().name()); // keep your earlier status in the new override
        }
        if (note != null) {
            value.put("note", note.strip());
        } else if (current.note() != null) {
            value.put("note", current.note());
        }
        String key = key(current);
        revokeOverrides(key); // latest edit wins
        jdbc.update("""
                        INSERT INTO user_override (id, instalment_key, field, value, last_replayed_at)
                        VALUES (?, ?, 'INSTALMENT_STATUS', ?::jsonb, now())""",
                Ids.newId(), key, json.writeValueAsString(value));
        audit.user("instalment", instalmentId, "SET_STATUS", value);
        return instalment(instalmentId);
    }

    @Override
    @Transactional
    public InstalmentView revert(UUID instalmentId) {
        InstalmentView current = instalment(instalmentId);
        revokeOverrides(key(current));
        jdbc.update("UPDATE instalment SET status_source = 'AUTO', note = NULL, updated_at = now() WHERE id = ?",
                instalmentId);
        recomputeAuto(List.of(instalmentId), today()); // from evidence (SPEC-046), else by date
        InstalmentView reverted = instalment(instalmentId);
        audit.user("instalment", instalmentId, "REVERT_STATUS", Map.of("status", reverted.status().name()));
        return reverted;
    }

    // ---- generation ---------------------------------------------------------------------------------------

    @Override
    @Transactional
    public void refresh(LocalDate today) {
        for (UUID id : jdbc.queryForList("SELECT id FROM investment WHERE active", UUID.class)) {
            materialise(id, today);
        }
        markMissed(today);
    }

    /** R-045-3: instalments from {@code tracked_from} to today + horizon; existing ones are left alone. */
    void materialise(UUID investmentId, LocalDate today) {
        Row inv = load(investmentId);
        if (!inv.active) {
            return;
        }
        LocalDate until = today.plusDays(settings.investmentsHorizonDays());
        for (LocalDate due : ScheduleGenerator.dueDates(inv.schedule(), inv.trackedFrom, until)) {
            jdbc.update("""
                            INSERT INTO instalment (id, investment_id, due_date, expected_paise)
                            VALUES (?, ?, ?, ?) ON CONFLICT (investment_id, due_date) DO NOTHING""",
                    Ids.newId(), investmentId, due, inv.amountPaise);
        }
    }

    /**
     * The automatic status from evidence (R-046-6/9): a debit or allotment → CONFIRMED, else a failed debit →
     * FAILED, else MISSED/SCHEDULED by date. Only {@code AUTO} instalments; {@code ids} null = all of them.
     */
    int recomputeAuto(List<UUID> ids, LocalDate today) {
        String sql = """
                UPDATE instalment i SET status = CASE
                    WHEN EXISTS (SELECT 1 FROM instalment_evidence e WHERE e.instalment_id = i.id
                                 AND e.kind IN ('BANK_DEBIT', 'AMC_CONFIRMATION')) THEN 'CONFIRMED'
                    WHEN EXISTS (SELECT 1 FROM instalment_evidence e WHERE e.instalment_id = i.id
                                 AND e.kind = 'FAILED_DEBIT') THEN 'FAILED'
                    WHEN i.due_date + v.grace_days < ? THEN 'MISSED'
                    ELSE 'SCHEDULED' END, updated_at = now()
                FROM investment v
                WHERE v.id = i.investment_id AND i.status_source = 'AUTO'""";
        if (ids == null) {
            return jdbc.update(sql, today);
        }
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.update(sql + " AND i.id = ANY(?)", ps -> {
            ps.setObject(1, today);
            ps.setArray(2, ps.getConnection().createArrayOf("uuid", ids.toArray()));
        });
    }

    /** R-045-7: automatic SCHEDULED instalments past due date + grace become MISSED. */
    int markMissed(LocalDate today) {
        return jdbc.update("""
                UPDATE instalment i SET status = 'MISSED', updated_at = now()
                FROM investment v
                WHERE v.id = i.investment_id AND i.status = 'SCHEDULED' AND i.status_source = 'AUTO'
                  AND i.due_date + v.grace_days < ?""", today);
    }

    private void deleteFutureAutoScheduled(UUID investmentId, LocalDate today) {
        jdbc.update("""
                DELETE FROM instalment WHERE investment_id = ? AND due_date >= ?
                  AND status = 'SCHEDULED' AND status_source = 'AUTO'""", investmentId, today);
    }

    private void revokeOverrides(String key) {
        jdbc.update("UPDATE user_override SET revoked_at = now() WHERE instalment_key = ? AND field = 'INSTALMENT_STATUS' "
                + "AND revoked_at IS NULL", key);
    }

    static String key(UUID investmentId, LocalDate dueDate) {
        return investmentId + ":" + dueDate;
    }

    private static String key(InstalmentView i) {
        return key(i.investmentId(), i.dueDate());
    }

    // ---- validation & mapping -------------------------------------------------------------------------------

    private void validate(String name, InvestmentType type, Long amount, UUID accountId, Schedule schedule,
                          List<String> matchText, Integer grace) {
        if (name == null || name.isBlank() || name.strip().length() > 100) {
            throw badRequest("VALIDATION_FAILED", "name must be 1-100 characters");
        }
        if (type == null) {
            throw badRequest("VALIDATION_FAILED", "type is required");
        }
        if (amount == null || amount <= 0) {
            throw badRequest("VALIDATION_FAILED", "amountPaise must be > 0");
        }
        if (grace != null && (grace < 0 || grace > 30)) {
            throw badRequest("VALIDATION_FAILED", "graceDays must be 0-30");
        }
        if (matchText != null && (matchText.size() > 20 || matchText.stream().anyMatch(t -> t == null || t.isBlank()
                || t.length() > 100))) {
            throw badRequest("VALIDATION_FAILED", "matchText: up to 20 non-empty entries of up to 100 characters");
        }
        ScheduleGenerator.validate(schedule);
        if (accountId != null && accounts.list().stream().noneMatch(a -> a.id().equals(accountId))) {
            throw badRequest("ACCOUNT_NOT_FOUND", "account " + accountId + " not found");
        }
    }

    private static Integer intervalFor(Frequency f, Integer intervalN) {
        return f == Frequency.EVERY_N_DAYS || f == Frequency.EVERY_N_MONTHS ? intervalN : null;
    }

    private static Integer dayFor(Frequency f, Integer day, LocalDate start) {
        return switch (f) {
            case MONTHLY, QUARTERLY, YEARLY, EVERY_N_MONTHS -> day != null ? day : start.getDayOfMonth();
            default -> null;
        };
    }

    private static List<String> matchText(List<String> m) {
        return m == null ? List.of() : m.stream().map(String::strip).toList();
    }

    private static LocalDate from(LocalDate d) {
        return d == null ? LocalDate.of(1970, 1, 1) : d;
    }

    private static LocalDate to(LocalDate d) {
        return d == null ? LocalDate.of(9999, 12, 31) : d;
    }

    private Row load(UUID id) {
        return jdbc.query("SELECT * FROM investment WHERE id = ?", this::row, id).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "INVESTMENT_NOT_FOUND",
                        "investment " + id + " not found"));
    }

    private InstalmentView instalment(UUID id) {
        return jdbc.query(INSTALMENT_SELECT + " WHERE i.id = ?", this::instalmentRow, id).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "INSTALMENT_NOT_FOUND",
                        "instalment " + id + " not found"));
    }

    private InvestmentView view(Row r) {
        LocalDate today = today();
        LocalDate next = r.active ? ScheduleGenerator.next(r.schedule(), today, 1).stream().findFirst().orElse(null) : null;
        InstalmentStatus last = jdbc.queryForList("""
                        SELECT status FROM instalment WHERE investment_id = ? AND due_date <= ?
                        ORDER BY due_date DESC LIMIT 1""", String.class, r.id, today).stream()
                .findFirst().map(InstalmentStatus::valueOf).orElse(null);
        return new InvestmentView(r.id, r.name, r.type, r.amountPaise, r.accountId, r.frequency, r.intervalN,
                r.scheduleDay, r.startDate, r.endDate, r.maturityDate, r.trackedFrom, r.matchText, r.graceDays,
                r.active, next, last, r.createdAt.toInstant());
    }

    /** Internal row shape. */
    private record Row(UUID id, String name, InvestmentType type, long amountPaise, UUID accountId, Frequency frequency,
                       Integer intervalN, Integer scheduleDay, LocalDate startDate, LocalDate endDate,
                       LocalDate maturityDate, LocalDate trackedFrom, List<String> matchText, int graceDays,
                       boolean active, OffsetDateTime createdAt) {
        Schedule schedule() {
            return new Schedule(frequency, intervalN, scheduleDay, startDate, endDate);
        }
    }

    @SuppressWarnings("unchecked")
    private Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getString("name"),
                InvestmentType.valueOf(rs.getString("type")), rs.getLong("amount_paise"),
                rs.getObject("account_id", UUID.class), Frequency.valueOf(rs.getString("frequency")),
                rs.getObject("interval_n", Integer.class), rs.getObject("schedule_day", Integer.class),
                rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                rs.getObject("maturity_date", LocalDate.class), rs.getObject("tracked_from", LocalDate.class),
                json.readValue(rs.getString("match_text"), List.class), rs.getInt("grace_days"),
                rs.getBoolean("active"), rs.getObject("created_at", OffsetDateTime.class));
    }

    private static final String INSTALMENT_SELECT = """
            SELECT i.id, i.investment_id, v.name AS investment_name, i.due_date, i.expected_paise, i.status,
                   i.status_source, i.note
            FROM instalment i JOIN investment v ON v.id = i.investment_id""";

    private InstalmentView instalmentRow(ResultSet rs, int n) throws SQLException {
        return new InstalmentView(rs.getObject("id", UUID.class), rs.getObject("investment_id", UUID.class),
                rs.getString("investment_name"), rs.getObject("due_date", LocalDate.class), rs.getLong("expected_paise"),
                InstalmentStatus.valueOf(rs.getString("status")), rs.getString("status_source"), rs.getString("note"));
    }

    private static ApiException badRequest(String code, String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, detail);
    }
}
