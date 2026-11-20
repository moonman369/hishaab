package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.parse.ParsedMessage.AccountType;
import in.moonman.hishaab.parse.ParsedMessage.Bank;
import in.moonman.hishaab.shared.Direction;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** SQL for SPEC-032. Callers own the transaction boundary. */
@Repository
class KindStore {

    /** A transaction as the kind rules see it. {@code accountType}/{@code bank} null when the account is unknown. */
    record KindTxn(UUID id, long amountPaise, Direction direction, Instant txnTime, UUID accountId, Bank bank,
                   AccountType accountType, UUID merchantId, String refNo, String kind, String kindSource,
                   UUID linkedTxnId, String status) {

        /** Still the pipeline's default kind for its direction, set automatically, unlinked and visible. */
        boolean isOpenForRules() {
            String defaultKind = direction == Direction.DR ? "SPEND" : "INCOME";
            return "AUTO".equals(kindSource) && defaultKind.equals(kind) && linkedTxnId == null
                    && !"HIDDEN".equals(status);
        }
    }

    private static final String SELECT = """
            SELECT t.id, t.amount_paise, t.direction, t.txn_time, t.account_id, a.bank, a.type AS account_type,
                   t.merchant_id, t.ref_no, t.kind, t.kind_source, t.linked_txn_id, t.status
            FROM transaction t LEFT JOIN account a ON a.id = t.account_id""";

    private final JdbcTemplate jdbc;

    KindStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<KindTxn> get(UUID id) {
        return jdbc.query(SELECT + "\nWHERE t.id = ?", this::row, id).stream().findFirst();
    }

    /**
     * Partner candidates: opposite direction, same amount (or {@code amountAtLeast}), still open for rules,
     * {@code txn_time} in [from, to], optional account / account-type / merchant constraints.
     */
    List<KindTxn> candidates(KindTxn t, Long exactAmount, Long amountAtLeast, Instant from, Instant to,
                             UUID sameAccount, UUID otherThanAccount, AccountType accountType, UUID sameMerchant) {
        Direction opposite = t.direction() == Direction.DR ? Direction.CR : Direction.DR;
        StringBuilder sql = new StringBuilder(SELECT).append("""

                WHERE t.id <> ? AND t.direction = ? AND t.kind = ? AND t.kind_source = 'AUTO'
                  AND t.linked_txn_id IS NULL AND t.status <> 'HIDDEN' AND t.txn_time BETWEEN ? AND ?""");
        List<Object> args = new ArrayList<>(List.of(t.id(), opposite.name(),
                opposite == Direction.DR ? "SPEND" : "INCOME", utc(from), utc(to)));
        if (exactAmount != null) {
            sql.append(" AND t.amount_paise = ?");
            args.add(exactAmount);
        }
        if (amountAtLeast != null) {
            sql.append(" AND t.amount_paise >= ?");
            args.add(amountAtLeast);
        }
        if (sameAccount != null) {
            sql.append(" AND t.account_id = ?");
            args.add(sameAccount);
        }
        if (otherThanAccount != null) {
            sql.append(" AND t.account_id IS NOT NULL AND t.account_id <> ?");
            args.add(otherThanAccount);
        }
        if (accountType != null) {
            sql.append(" AND a.type = ?");
            args.add(accountType.name());
        }
        if (sameMerchant != null) {
            sql.append(" AND t.merchant_id = ?");
            args.add(sameMerchant);
        }
        sql.append(" ORDER BY t.txn_time DESC, t.id");
        return jdbc.query(sql.toString(), this::row, args.toArray());
    }

    /** The visible transaction holding (ref, direction), if any. */
    Optional<KindTxn> byRef(String refNo, Direction direction) {
        return jdbc.query(SELECT + "\nWHERE t.ref_no = ? AND t.direction = ? AND t.status <> 'HIDDEN'", this::row,
                refNo, direction.name()).stream().findFirst();
    }

    /** Lowercased bodies of all evidence messages (read-only). */
    String text(UUID txnId) {
        List<String> bodies = jdbc.queryForList("""
                        SELECT r.body FROM transaction_evidence e
                        JOIN parsed_record p ON p.id = e.parsed_record_id
                        JOIN raw_message r ON r.id = p.raw_message_id
                        WHERE e.transaction_id = ?""", String.class, txnId);
        return KindRules.normalise(String.join("\n", bodies));
    }

    /** An account's own last 4 plus its aliases. */
    List<String> numbers(UUID accountId) {
        if (accountId == null) {
            return List.of();
        }
        return jdbc.queryForList("""
                SELECT last4 FROM account WHERE id = ?
                UNION SELECT last4 FROM account_alias WHERE account_id = ?""", String.class, accountId, accountId);
    }

    /** Both sides get the kind and point at each other; reversals are hidden from totals (R-032-3). */
    void pair(UUID a, UUID b, String kind, boolean hide, String kindSource) {
        for (UUID[] p : new UUID[][]{{a, b}, {b, a}}) {
            jdbc.update("""
                            UPDATE transaction SET kind = ?, linked_txn_id = ?, kind_source = ?,
                                   status = CASE WHEN ? THEN 'HIDDEN' ELSE status END, updated_at = now()
                            WHERE id = ?""",
                    kind, p[1], kindSource, hide, p[0]);
        }
    }

    /** One side only (refund → its debit, or a single kind you chose). */
    void setKind(UUID id, String kind, UUID linkedTxnId, String kindSource) {
        jdbc.update("UPDATE transaction SET kind = ?, linked_txn_id = ?, kind_source = ?, updated_at = now() WHERE id = ?",
                kind, linkedTxnId, kindSource, id);
    }

    /**
     * Before a transaction is removed (reprocessing), its automatically paired partners go back to their default
     * kind so the pair can form again with the rebuilt transaction.
     */
    List<UUID> releasePartners(UUID txnId) {
        List<UUID> partners = jdbc.queryForList(
                "SELECT id FROM transaction WHERE linked_txn_id = ? AND kind_source = 'AUTO'", UUID.class, txnId);
        jdbc.update("""
                UPDATE transaction SET kind = CASE WHEN direction = 'DR' THEN 'SPEND' ELSE 'INCOME' END,
                       status = CASE WHEN kind = 'REVERSAL' AND status = 'HIDDEN' THEN 'CONFIRMED' ELSE status END,
                       linked_txn_id = NULL, updated_at = now()
                WHERE linked_txn_id = ? AND kind_source = 'AUTO'""", txnId);
        return partners;
    }

    private KindTxn row(ResultSet rs, int n) throws SQLException {
        String bank = rs.getString("bank");
        String type = rs.getString("account_type");
        return new KindTxn(rs.getObject("id", UUID.class), rs.getLong("amount_paise"),
                Direction.valueOf(rs.getString("direction")),
                rs.getObject("txn_time", OffsetDateTime.class).toInstant(), rs.getObject("account_id", UUID.class),
                bank == null ? null : Bank.valueOf(bank), type == null ? null : AccountType.valueOf(type),
                rs.getObject("merchant_id", UUID.class), rs.getString("ref_no"), rs.getString("kind"),
                rs.getString("kind_source"), rs.getObject("linked_txn_id", UUID.class), rs.getString("status"));
    }

    private static OffsetDateTime utc(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
