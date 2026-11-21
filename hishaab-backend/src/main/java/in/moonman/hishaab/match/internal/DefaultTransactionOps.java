package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.match.TransactionOps;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.shared.Direction;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class DefaultTransactionOps implements TransactionOps {

    private final JdbcTemplate jdbc;
    private final TransactionStore store;
    private final Matcher matcher;
    private final ReviewService review;

    DefaultTransactionOps(JdbcTemplate jdbc, TransactionStore store, Matcher matcher,
                          ReviewService review) {
        this.jdbc = jdbc;
        this.store = store;
        this.matcher = matcher;
        this.review = review;
    }

    @Override
    public Optional<TxnInfo> find(UUID id) {
        return jdbc.query("""
                        SELECT t.id, t.amount_paise, t.direction, t.txn_time, t.account_id, t.kind, t.kind_source,
                               t.status, m.name AS merchant_name
                        FROM transaction t LEFT JOIN merchant m ON m.id = t.merchant_id WHERE t.id = ?""",
                (rs, n) -> new TxnInfo(rs.getObject("id", UUID.class), rs.getLong("amount_paise"),
                        Direction.valueOf(rs.getString("direction")),
                        rs.getObject("txn_time", OffsetDateTime.class).toInstant(),
                        rs.getObject("account_id", UUID.class), rs.getString("kind"), rs.getString("kind_source"),
                        rs.getString("status"), null, rs.getString("merchant_name")),
                id).stream().findFirst().map(t -> new TxnInfo(t.id(), t.amountPaise(), t.direction(), t.txnTime(),
                t.accountId(), t.kind(), t.kindSource(), t.status(), store.anchorRawMessageId(id).orElse(null),
                t.counterparty()));
    }

    @Override
    public Optional<UUID> transactionForAnchor(String anchorRawMessageId) {
        return matcher.transactionForAnchor(anchorRawMessageId);
    }

    @Override
    public String text(UUID id) {
        return String.join("\n", jdbc.queryForList("""
                SELECT r.body FROM transaction_evidence e
                JOIN parsed_record p ON p.id = e.parsed_record_id
                JOIN raw_message r ON r.id = p.raw_message_id
                WHERE e.transaction_id = ? ORDER BY r.received_at, r.id""", String.class, id));
    }

    @Override
    public List<UUID> transactionsWithEvidenceFrom(String rawMessageId) {
        return store.transactionsWithEvidenceFrom(rawMessageId);
    }

    @Override
    public void markInvestment(UUID id) {
        int changed = jdbc.update("""
                UPDATE transaction SET kind = 'INVESTMENT', updated_at = now()
                WHERE id = ? AND kind_source = 'AUTO' AND kind <> 'INVESTMENT'""", id);
        if (changed == 1) {
            // R-032-7: kind rules never touch investments, so a kind question about it is settled.
            store.anchorRawMessageId(id).ifPresent(a -> review.autoClose(KindDetector.key(a, id)));
        }
    }

    @Override
    public void unmarkInvestment(UUID id) {
        jdbc.update("""
                UPDATE transaction SET kind = CASE WHEN direction = 'DR' THEN 'SPEND' ELSE 'INCOME' END,
                       updated_at = now()
                WHERE id = ? AND kind_source = 'AUTO' AND kind = 'INVESTMENT'""", id);
    }

    @Override
    public void markSpendByUser(UUID id) {
        store.setKindByUser(id, "SPEND");
    }

    @Override
    public void setPending(UUID id) {
        jdbc.update("UPDATE transaction SET status = 'PENDING', updated_at = now() WHERE id = ? AND status = 'CONFIRMED'",
                id);
    }

    @Override
    public void confirmIfSettled(UUID id, UUID resolvingItemId) {
        matcher.confirmIfSettled(id, resolvingItemId);
    }
}
