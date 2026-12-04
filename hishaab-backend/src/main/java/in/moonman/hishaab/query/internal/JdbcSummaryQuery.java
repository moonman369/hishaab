package in.moonman.hishaab.query.internal;

import in.moonman.hishaab.mail.MailScan;
import in.moonman.hishaab.query.SummaryQuery;
import in.moonman.hishaab.query.TransactionQuery.Filter;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.shared.Direction;
import in.moonman.hishaab.shared.TimeConfig;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** SPEC-041. One consistent snapshot (repeatable read) for all the numbers of one summary. */
@Service
class JdbcSummaryQuery implements SummaryQuery {

    /**
     * R-041-1 as decided by Ayan (2026-11-22): spend lines are confirmed SPEND debits (+amount) and the confirmed
     * refunds linked to them (-amount). A refund keeps the purchase's merchant and category (it is linked to the
     * actual spend) but counts on its own date and account (the month's cash flow). For a split purchase that is
     * the original's merchant and category: which part was refunded is not guessed (H-9).
     */
    private static final String LINES = """
            lines AS (
              SELECT d.id, d.amount_paise, d.direction, d.txn_time, d.account_id, d.merchant_id, d.category_id,
                     d.category_source, d.channel, d.kind, d.status, d.note, d.ref_no, d.amount_paise AS delta
              FROM transaction d WHERE d.direction = 'DR' AND d.kind = 'SPEND' AND d.status = 'CONFIRMED'
              UNION ALL
              SELECT r.id, r.amount_paise, r.direction, r.txn_time, r.account_id, d.merchant_id, d.category_id,
                     d.category_source, r.channel, r.kind, r.status, r.note, r.ref_no, -r.amount_paise AS delta
              FROM transaction r JOIN transaction d ON d.id = r.linked_txn_id
              WHERE r.kind = 'REFUND' AND r.direction = 'CR' AND r.status = 'CONFIRMED'
                AND d.direction = 'DR' AND d.kind = 'SPEND'
                AND (d.status = 'CONFIRMED' OR EXISTS (SELECT 1 FROM transaction part -- a split purchase: its parts count
                                                       WHERE part.parent_txn_id = d.id AND part.status = 'CONFIRMED')))""";

    private final JdbcTemplate jdbc;
    private final ReviewService review;
    private final Clock clock;
    private final MailScan mail;

    JdbcSummaryQuery(JdbcTemplate jdbc, ReviewService review, Clock clock, MailScan mail) {
        this.jdbc = jdbc;
        this.review = review;
        this.clock = clock;
        this.mail = mail;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Summary summary(Filter filter, GroupBy groupBy) {
        Filter f = withDefaultMonth(filter == null ? Filter.none() : filter);
        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        TransactionSql.filters(f, false, where, args);
        // Spend lines take every filter except direction and kind: spend is DR/SPEND by definition, so a filter
        // that excludes those excludes all spend.
        List<String> lineWhere = new ArrayList<>();
        TransactionSql.filters(new Filter(f.from(), f.to(), null, Set.of(), f.accountIds(), f.categoryIds(),
                f.merchantIds(), f.minPaise(), f.maxPaise(), f.channels(), f.source(), Set.of(), f.categorySources(),
                f.q()), false, lineWhere, args);
        boolean spendExcluded = f.direction() == Direction.CR
                || f.kinds() != null && !f.kinds().isEmpty() && !f.kinds().contains("SPEND");
        if (spendExcluded) {
            lineWhere.add("FALSE");
        }
        String base = "WITH f AS (SELECT t.* FROM transaction t LEFT JOIN merchant m ON m.id = t.merchant_id"
                + (where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where)) + "),\n" + LINES
                + ",\nspend AS (SELECT t.* FROM lines t LEFT JOIN merchant m ON m.id = t.merchant_id"
                + (lineWhere.isEmpty() ? "" : " WHERE " + String.join(" AND ", lineWhere)) + ")";

        Map<String, Object> totals = jdbc.queryForMap(base + """

                SELECT
                  (SELECT COALESCE(sum(delta), 0) FROM spend) AS spent,
                  (SELECT COALESCE(-sum(delta) FILTER (WHERE delta < 0), 0) FROM spend) AS refunds,
                  (SELECT COALESCE(sum(amount_paise), 0) FROM f
                    WHERE direction = 'CR' AND kind = 'INCOME' AND status = 'CONFIRMED') AS received,
                  (SELECT COALESCE(sum(amount_paise), 0) FROM f
                    WHERE direction = 'CR' AND status = 'CONFIRMED' AND kind NOT IN ('TRANSFER', 'CC_PAYMENT')) AS inflow,
                  (SELECT COALESCE(sum(amount_paise), 0) FROM f WHERE status = 'PENDING') AS pending,
                  (SELECT count(*) FROM f WHERE status = 'PENDING') AS pending_count,
                  (SELECT COALESCE(sum(amount_paise), 0) FROM f
                    WHERE kind = 'INVESTMENT' AND status = 'CONFIRMED'
                      AND NOT EXISTS (SELECT 1 FROM instalment_evidence e WHERE e.transaction_id = f.id))
                    AS invested_unlinked""", args.toArray());

        long invested = number(totals.get("invested_unlinked")) + instalmentsInvested(f);
        List<Group> groups = groupBy == null ? null : groups(base, args, groupBy);
        OffsetDateTime lastSync = jdbc.queryForObject(
                "SELECT max(last_sync_at) FROM device WHERE revoked_at IS NULL", OffsetDateTime.class);
        OffsetDateTime lastScan = jdbc.queryForObject(
                "SELECT max(finished_at) FROM scan_run WHERE status IN ('SUCCESS', 'PARTIAL')", OffsetDateTime.class);
        MailScan.State state = mail.state(); // R-041-7
        return new Summary(f.from(), f.to(), number(totals.get("spent")), number(totals.get("received")), number(totals.get("inflow")),
                number(totals.get("refunds")), invested, number(totals.get("pending")),
                number(totals.get("pending_count")), groups, lastSync == null ? null : lastSync.toInstant(),
                lastScan == null ? null : lastScan.toInstant(), review.openCount(),
                SourceMode.valueOf(state.mode().name()), new Mail(state.status().name(), state.lastFetchAt()));
    }

    /**
     * R-041-6: instalments CONFIRMED or MARKED_PAID and due in the period; the linked bank debit's amount if there
     * is one, else the expected amount.
     */
    private long instalmentsInvested(Filter f) {
        StringBuilder sql = new StringBuilder("""
                SELECT COALESCE(sum(COALESCE(bt.amount_paise, i.expected_paise)), 0)
                FROM instalment i JOIN investment v ON v.id = i.investment_id
                LEFT JOIN LATERAL (
                  SELECT t.amount_paise, t.account_id FROM instalment_evidence e
                  JOIN transaction t ON t.id = e.transaction_id
                  WHERE e.instalment_id = i.id AND e.kind = 'BANK_DEBIT' ORDER BY e.created_at, e.id LIMIT 1) bt ON true
                WHERE i.status IN ('CONFIRMED', 'MARKED_PAID')""");
        List<Object> args = new ArrayList<>();
        if (f.from() != null) {
            sql.append(" AND i.due_date >= ?");
            args.add(f.from());
        }
        if (f.to() != null) {
            sql.append(" AND i.due_date <= ?");
            args.add(f.to());
        }
        if (f.accountIds() != null && !f.accountIds().isEmpty()) {
            String marks = String.join(", ", f.accountIds().stream().map(x -> "?").toList());
            sql.append(" AND (v.account_id IN (").append(marks).append(") OR bt.account_id IN (").append(marks).append("))");
            List<UUID> ids = f.accountIds().stream().sorted().toList();
            args.addAll(ids);
            args.addAll(ids);
        }
        Long sum = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        return sum == null ? 0 : sum;
    }

    private List<Group> groups(String base, List<Object> args, GroupBy by) {
        String ist = "(s.txn_time AT TIME ZONE 'Asia/Kolkata')";
        String[] keyLabelJoin = switch (by) {
            case CATEGORY -> new String[]{"COALESCE(tc.id::text, 'none')", "COALESCE(tc.name, 'Uncategorised')",
                    "LEFT JOIN category c ON c.id = s.category_id LEFT JOIN category tc ON tc.id = COALESCE(c.parent_id, c.id)"};
            case MERCHANT -> new String[]{"COALESCE(gm.id::text, 'none')", "COALESCE(gm.name, 'Unknown merchant')",
                    "LEFT JOIN merchant gm ON gm.id = s.merchant_id"};
            case ACCOUNT -> new String[]{"COALESCE(ga.id::text, 'none')", "COALESCE(ga.nickname, 'Unknown account')",
                    "LEFT JOIN account ga ON ga.id = s.account_id"};
            case DAY -> new String[]{"to_char(" + ist + ", 'YYYY-MM-DD')", "to_char(" + ist + ", 'YYYY-MM-DD')", ""};
            case WEEK -> new String[]{"to_char(date_trunc('week', " + ist + "), 'YYYY-MM-DD')",
                    "to_char(date_trunc('week', " + ist + "), 'YYYY-MM-DD')", ""}; // Monday of the ISO week
            case MONTH -> new String[]{"to_char(" + ist + ", 'YYYY-MM')", "to_char(" + ist + ", 'YYYY-MM')", ""};
        };
        boolean time = by == GroupBy.DAY || by == GroupBy.WEEK || by == GroupBy.MONTH;
        String sql = base + "\nSELECT " + keyLabelJoin[0] + " AS key, " + keyLabelJoin[1] + " AS label, "
                + "sum(s.delta) AS spent, count(*) FILTER (WHERE s.delta > 0) AS n FROM spend s " + keyLabelJoin[2]
                + " GROUP BY 1, 2 ORDER BY " + (time ? "1" : "3 DESC, 2, 1");
        return jdbc.query(sql, (rs, n) -> new Group(rs.getString("key"), rs.getString("label"), rs.getLong("spent"),
                rs.getLong("n")), args.toArray());
    }

    /** No dates at all → the current month in IST. */
    private Filter withDefaultMonth(Filter f) {
        if (f.from() != null || f.to() != null) {
            return f;
        }
        LocalDate today = LocalDate.now(clock.withZone(TimeConfig.IST));
        return new Filter(today.withDayOfMonth(1), today.withDayOfMonth(today.lengthOfMonth()), f.direction(),
                f.kinds(), f.accountIds(), f.categoryIds(), f.merchantIds(), f.minPaise(), f.maxPaise(), f.channels(),
                f.source(), f.statuses(), f.categorySources(), f.q());
    }

    private static long number(Object o) {
        return o == null ? 0 : ((Number) o).longValue();
    }
}
