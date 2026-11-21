package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.match.BalanceCheck;
import in.moonman.hishaab.match.internal.BalanceGaps.Gap;
import in.moonman.hishaab.match.internal.BalanceGaps.Row;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.review.ReviewService.OpenItem;
import in.moonman.hishaab.review.ReviewService.OpenReview;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.settings.SettingsService;
import in.moonman.hishaab.shared.Direction;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * SPEC-035. Savings accounts only (R-035-6): card messages print an available limit, not a balance. Review items
 * are keyed by account + anchor messages, so they survive rebuilds; gaps that disappear are auto-closed (R-035-5).
 */
@Component
class BalanceChecker implements BalanceCheck {

    private static final Logger log = LoggerFactory.getLogger(BalanceChecker.class);

    /**
     * R-035-1/3: confirmed and pending transactions plus hidden reversals (money did move), in time order; ties
     * broken by when the bank sent the first message. The printed balance comes from the SMS when there is one.
     */
    private static final String ROWS = """
            SELECT t.id, t.amount_paise, t.direction, t.txn_time,
                   (SELECT p.balance_after_paise FROM transaction_evidence e
                      JOIN parsed_record p ON p.id = e.parsed_record_id JOIN raw_message r ON r.id = p.raw_message_id
                    WHERE e.transaction_id = t.id AND p.balance_after_paise IS NOT NULL
                    ORDER BY (r.source = 'SMS') DESC, r.received_at, r.id LIMIT 1) AS balance,
                   a.anchor, a.anchor_at
            FROM transaction t
            LEFT JOIN LATERAL (
              SELECT r.id AS anchor, r.received_at AS anchor_at FROM transaction_evidence e
                JOIN parsed_record p ON p.id = e.parsed_record_id JOIN raw_message r ON r.id = p.raw_message_id
              WHERE e.transaction_id = t.id ORDER BY r.received_at, r.id LIMIT 1) a ON true
            WHERE t.account_id = ? AND (t.status <> 'HIDDEN' OR t.kind = 'REVERSAL')
            ORDER BY t.txn_time, a.anchor_at, t.id""";

    private final JdbcTemplate jdbc;
    private final ReviewService review;
    private final SettingsService settings;
    private final Clock clock;

    BalanceChecker(JdbcTemplate jdbc, ReviewService review, SettingsService settings, Clock clock) {
        this.jdbc = jdbc;
        this.review = review;
        this.settings = settings;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Result run() {
        int staleDays = settings.balanceStaleDays();
        Instant cutoff = clock.instant().minus(Duration.ofDays(staleDays));
        List<OpenItem> openGaps = review.findOpen(ReviewType.BALANCE_GAP);
        int gapsFound = 0;
        int opened = 0;
        int closed = 0;
        int stale = 0;
        int openedStale = 0;
        List<UUID> accounts = savingsAccounts();
        for (UUID accountId : accounts) {
            List<Row> rows = rows(accountId);

            // R-035-2 / R-035-5
            Set<String> current = new HashSet<>();
            for (Gap g : BalanceGaps.find(rows)) {
                String key = gapKey(accountId, g);
                current.add(key);
                gapsFound++;
                if (review.open(new OpenReview(ReviewType.BALANCE_GAP, key, gapPayload(accountId, g), null, null))) {
                    opened++;
                }
            }
            for (OpenItem item : openGaps) {
                if (accountId.toString().equals(item.payload().get("accountId")) && !current.contains(item.dedupKey())
                        && review.autoClose(item.dedupKey())) {
                    closed++;
                }
            }

            // R-035-7
            Instant lastBalanceAt = lastBalanceAt(rows);
            boolean active = rows.stream().anyMatch(r -> !r.txnTime().isBefore(cutoff));
            String staleKey = staleKey(accountId);
            if (active && (lastBalanceAt == null || lastBalanceAt.isBefore(cutoff))) {
                stale++;
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("accountId", accountId.toString());
                payload.put("lastBalanceAt", lastBalanceAt == null ? null : lastBalanceAt.toString());
                payload.put("staleDays", staleDays);
                if (review.open(new OpenReview(ReviewType.BALANCE_STALE, staleKey, payload, null, null))
                        || review.reopenIfClosedBefore(staleKey, cutoff, payload)) {
                    openedStale++;
                }
            } else {
                review.autoClose(staleKey);
            }
        }
        log.info("event=balance_check accounts={} gaps={} openedGaps={} closedGaps={} stale={}", accounts.size(),
                gapsFound, opened, closed, stale);
        return new Result(accounts.size(), gapsFound, opened, closed, stale, openedStale, statuses());
    }

    @Override
    @Transactional(readOnly = true)
    public List<AccountStatus> statuses() {
        Set<String> withGap = accountsWithOpen(ReviewType.BALANCE_GAP);
        Set<String> withStale = accountsWithOpen(ReviewType.BALANCE_STALE);
        Map<UUID, Instant> lastBalance = new java.util.HashMap<>();
        jdbc.query("""
                SELECT t.account_id, max(t.txn_time) AS last_at FROM transaction t
                JOIN transaction_evidence e ON e.transaction_id = t.id
                JOIN parsed_record p ON p.id = e.parsed_record_id
                WHERE p.balance_after_paise IS NOT NULL AND (t.status <> 'HIDDEN' OR t.kind = 'REVERSAL')
                GROUP BY t.account_id""", rs -> {
            lastBalance.put(rs.getObject("account_id", UUID.class),
                    rs.getObject("last_at", OffsetDateTime.class).toInstant());
        });
        List<AccountStatus> result = new ArrayList<>();
        for (UUID id : savingsAccounts()) {
            Status status = withGap.contains(id.toString()) ? Status.GAP
                    : withStale.contains(id.toString()) ? Status.STALE : Status.OK;
            result.add(new AccountStatus(id, status, lastBalance.get(id)));
        }
        return result;
    }

    private Set<String> accountsWithOpen(ReviewType type) {
        Set<String> ids = new HashSet<>();
        for (OpenItem item : review.findOpen(type)) {
            Object id = item.payload().get("accountId");
            if (id != null) {
                ids.add(id.toString());
            }
        }
        return ids;
    }

    private List<UUID> savingsAccounts() {
        return jdbc.queryForList("SELECT id FROM account WHERE type = 'SAVINGS' ORDER BY bank, last4", UUID.class);
    }

    List<Row> rows(UUID accountId) {
        return jdbc.query(ROWS, (rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("anchor"),
                rs.getLong("amount_paise"), Direction.valueOf(rs.getString("direction")),
                rs.getObject("txn_time", OffsetDateTime.class).toInstant(), rs.getObject("balance", Long.class)),
                accountId);
    }

    private static Instant lastBalanceAt(List<Row> rows) {
        return rows.stream().filter(r -> r.balanceAfterPaise() != null).map(Row::txnTime)
                .max(Instant::compareTo).orElse(null);
    }

    static String gapKey(UUID accountId, Gap g) {
        return "BALANCE_GAP:" + accountId + ":" + Objects.requireNonNullElse(g.from().anchorRawMessageId(),
                g.from().transactionId().toString()) + ":" + Objects.requireNonNullElse(g.to().anchorRawMessageId(),
                g.to().transactionId().toString());
    }

    static String staleKey(UUID accountId) {
        return "BALANCE_STALE:" + accountId;
    }

    private static Map<String, Object> gapPayload(UUID accountId, Gap g) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("accountId", accountId.toString());
        payload.put("from", g.from().txnTime().toString());
        payload.put("to", g.to().txnTime().toString());
        payload.put("expectedPaise", g.expectedPaise());
        payload.put("actualPaise", g.actualPaise());
        payload.put("fromRawMessageId", g.from().anchorRawMessageId());
        payload.put("toRawMessageId", g.to().anchorRawMessageId());
        return payload;
    }
}
