package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.match.Balances;
import in.moonman.hishaab.match.internal.BalanceGaps.Row;
import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.Direction;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** {@link Balances}: anchors you set live in {@code balance_anchor}; printed balances come from the balance check rows. */
@Component
class JdbcBalances implements Balances {

    private final JdbcTemplate jdbc;
    private final BalanceChecker checker;
    private final Clock clock;

    JdbcBalances(JdbcTemplate jdbc, BalanceChecker checker, Clock clock) {
        this.jdbc = jdbc;
        this.checker = checker;
        this.clock = clock;
    }

    /** The result for one account; {@code amountPaise} null = no known balance. */
    record Computed(Long amountPaise, Instant asOf, AnchorSource source, Long anchorPaise, Instant anchorAt) {
    }

    /**
     * Pure: the newest known balance (yours at {@code userAt}, or the last printed one; yours wins a tie) plus the
     * credits and minus the debits after it. Rows are in time order (the balance check's order).
     */
    static Computed compute(List<Row> rows, Long userPaise, Instant userAt) {
        int printed = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).balanceAfterPaise() != null) {
                printed = i;
            }
        }
        Instant printedAt = printed < 0 ? null : rows.get(printed).txnTime();
        boolean useUser = userAt != null && userPaise != null && (printedAt == null || !userAt.isBefore(printedAt));
        if (useUser) {
            long amount = userPaise;
            Instant asOf = userAt;
            for (Row r : rows) {
                if (r.txnTime().isAfter(userAt)) {
                    amount += delta(r);
                    asOf = r.txnTime();
                }
            }
            return new Computed(amount, asOf, AnchorSource.USER, userPaise, userAt);
        }
        if (printed < 0) {
            return new Computed(null, null, null, null, null);
        }
        long start = rows.get(printed).balanceAfterPaise();
        long amount = start;
        Instant asOf = printedAt;
        for (int i = printed + 1; i < rows.size(); i++) {
            amount += delta(rows.get(i));
            asOf = rows.get(i).txnTime();
        }
        return new Computed(amount, asOf, AnchorSource.SMS, start, printedAt);
    }

    private static long delta(Row r) {
        return r.direction() == Direction.CR ? r.amountPaise() : -r.amountPaise();
    }

    @Override
    @Transactional(readOnly = true)
    public Summary current() {
        Map<UUID, Object[]> anchors = new java.util.HashMap<>();
        jdbc.query("SELECT account_id, amount_paise, as_of FROM balance_anchor", rs -> {
            anchors.put(rs.getObject("account_id", UUID.class), new Object[]{rs.getLong("amount_paise"),
                    rs.getObject("as_of", OffsetDateTime.class).toInstant()});
        });
        List<AccountBalance> list = new ArrayList<>();
        long total = 0;
        int without = 0;
        for (Map<String, Object> a : jdbc.queryForList(
                "SELECT id, nickname FROM account WHERE type = 'SAVINGS' ORDER BY bank, nickname, id")) {
            UUID id = (UUID) a.get("id");
            Object[] anchor = anchors.get(id);
            Computed c = compute(checker.rows(id), anchor == null ? null : (Long) anchor[0],
                    anchor == null ? null : (Instant) anchor[1]);
            if (c.amountPaise() == null) {
                without++;
            } else {
                total += c.amountPaise();
            }
            list.add(new AccountBalance(id, (String) a.get("nickname"), c.amountPaise(), c.asOf(), c.source(),
                    c.anchorPaise(), c.anchorAt()));
        }
        return new Summary(total, without, list);
    }

    @Override
    @Transactional
    public AccountBalance set(UUID accountId, long amountPaise, Instant asOf) {
        Instant at = asOf == null ? clock.instant() : asOf;
        if (at.isAfter(clock.instant())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_BALANCE", "asOf cannot be in the future");
        }
        String type = jdbc.query("SELECT type FROM account WHERE id = ?", rs -> rs.next() ? rs.getString(1) : null,
                accountId);
        if (type == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "account " + accountId + " not found");
        }
        if (!"SAVINGS".equals(type)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BALANCE_NOT_SUPPORTED",
                    "a balance can only be set for a savings account (cards print a limit)");
        }
        jdbc.update("""
                INSERT INTO balance_anchor (account_id, amount_paise, as_of, set_at) VALUES (?, ?, ?, ?)
                ON CONFLICT (account_id) DO UPDATE SET amount_paise = EXCLUDED.amount_paise, as_of = EXCLUDED.as_of,
                  set_at = EXCLUDED.set_at""", accountId, amountPaise, Timestamp.from(at), Timestamp.from(clock.instant()));
        return current().accounts().stream().filter(b -> b.accountId().equals(accountId)).findFirst().orElseThrow();
    }

    @Override
    @Transactional
    public void clear(UUID accountId) {
        jdbc.update("DELETE FROM balance_anchor WHERE account_id = ?", accountId);
    }
}
