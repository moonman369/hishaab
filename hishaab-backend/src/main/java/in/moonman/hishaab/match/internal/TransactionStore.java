package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.match.internal.MatchDecider.Cand;
import in.moonman.hishaab.match.internal.MatchDecider.Method;
import in.moonman.hishaab.shared.Channel;
import in.moonman.hishaab.shared.Direction;
import in.moonman.hishaab.shared.Ids;
import in.moonman.hishaab.shared.Source;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC access to {@code transaction} and {@code transaction_evidence}. Callers own the transaction boundary. */
@Repository
class TransactionStore {

    /** A transaction as candidate plus the nullable fields evidence may fill in (R-031-4). */
    record Txn(Cand cand, UUID merchantId) {
    }

    private static final String CAND_SELECT = """
            SELECT t.id, t.amount_paise, t.direction, t.account_id, t.channel, t.ref_no, t.txn_time, t.merchant_id,
                   ARRAY(SELECT DISTINCT e.source FROM transaction_evidence e WHERE e.transaction_id = t.id) AS sources
            FROM transaction t""";

    private final JdbcTemplate jdbc;

    TransactionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    boolean hasEvidence(UUID parsedRecordId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM transaction_evidence WHERE parsed_record_id = ?)", Boolean.class,
                parsedRecordId));
    }

    Optional<Txn> get(UUID transactionId) {
        return jdbc.query(CAND_SELECT + " WHERE t.id = ?", (rs, n) -> txn(rs), transactionId).stream().findFirst();
    }

    /** R-031-1: the visible transaction holding this (ref, direction), if any. */
    Optional<Cand> findByRef(String refNo, Direction direction) {
        return jdbc.query(CAND_SELECT + " WHERE t.ref_no = ? AND t.direction = ? AND t.status <> 'HIDDEN'",
                (rs, n) -> txn(rs).cand(), refNo, direction.name()).stream().findFirst();
    }

    boolean refTakenByOther(String refNo, Direction direction, UUID exceptId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM transaction WHERE ref_no = ? AND direction = ? AND status <> 'HIDDEN'
                                       AND id <> ?)""",
                Boolean.class, refNo, direction.name(), exceptId));
    }

    /** Coarse SQL pre-filter for R-031-3; {@link MatchDecider} applies the exact rules. */
    List<Cand> windowPool(UUID accountId, long amountPaise, Direction direction, Instant around, Duration window) {
        return jdbc.query(CAND_SELECT + "\n" + """
                         WHERE t.account_id = ? AND t.amount_paise = ? AND t.direction = ? AND t.status <> 'HIDDEN'
                           AND t.txn_time BETWEEN ? AND ?
                         ORDER BY t.txn_time, t.id""",
                (rs, n) -> txn(rs).cand(), accountId, amountPaise, direction.name(),
                utc(around.minus(window)), utc(around.plus(window)));
    }

    UUID insert(long amountPaise, Direction direction, Instant txnTime, UUID accountId, UUID merchantId,
                Channel channel, String kind, String status, String refNo) {
        UUID id = Ids.newId();
        jdbc.update("""
                        INSERT INTO transaction (id, amount_paise, direction, txn_time, account_id, merchant_id, channel,
                                                 kind, status, ref_no)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                id, amountPaise, direction.name(), utc(txnTime), accountId, merchantId, channel.name(), kind, status,
                refNo);
        return id;
    }

    void addEvidence(UUID transactionId, UUID parsedRecordId, Source source, Method method) {
        jdbc.update("""
                        INSERT INTO transaction_evidence (id, transaction_id, parsed_record_id, source, match_method, score)
                        VALUES (?, ?, ?, ?, ?, ?)""",
                Ids.newId(), transactionId, parsedRecordId, source.name(), method.name(), score(method));
    }

    void setRef(UUID id, String refNo) {
        jdbc.update("UPDATE transaction SET ref_no = ?, updated_at = now() WHERE id = ?", refNo, id);
    }

    void setAccount(UUID id, UUID accountId) {
        jdbc.update("UPDATE transaction SET account_id = ?, updated_at = now() WHERE id = ?", accountId, id);
    }

    void setMerchant(UUID id, UUID merchantId) {
        jdbc.update("UPDATE transaction SET merchant_id = ?, updated_at = now() WHERE id = ?", merchantId, id);
    }

    void setStatus(UUID id, String status) {
        jdbc.update("UPDATE transaction SET status = ?, updated_at = now() WHERE id = ?", status, id);
    }

    boolean isPending(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM transaction WHERE id = ? AND status = 'PENDING')", Boolean.class, id));
    }

    boolean isHidden(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM transaction WHERE id = ? AND status = 'HIDDEN')", Boolean.class, id));
    }

    void moveEvidence(UUID fromTxnId, UUID intoTxnId) {
        jdbc.update("UPDATE transaction_evidence SET transaction_id = ? WHERE transaction_id = ?", intoTxnId, fromTxnId);
    }

    /** The transaction holding evidence from this raw message, if any (anchor → transaction, R-034-1). */
    Optional<UUID> transactionWithEvidenceFrom(String rawMessageId) {
        return jdbc.queryForList("""
                        SELECT e.transaction_id FROM transaction_evidence e
                        JOIN parsed_record p ON p.id = e.parsed_record_id
                        WHERE p.raw_message_id = ? LIMIT 1""", UUID.class, rawMessageId).stream().findFirst();
    }

    void setNote(UUID id, String note) {
        jdbc.update("UPDATE transaction SET note = ?, updated_at = now() WHERE id = ?", note, id);
    }

    void setKindByUser(UUID id, String kind) {
        jdbc.update("UPDATE transaction SET kind = ?, kind_source = 'USER', updated_at = now() WHERE id = ?", kind, id);
    }

    Optional<String> anchorRawMessageId(UUID txnId) {
        return jdbc.queryForList("""
                        SELECT r.id FROM transaction_evidence e
                        JOIN parsed_record p ON p.id = e.parsed_record_id
                        JOIN raw_message r ON r.id = p.raw_message_id
                        WHERE e.transaction_id = ? ORDER BY r.received_at, r.id LIMIT 1""",
                String.class, txnId).stream().findFirst();
    }

    void setChannel(UUID id, Channel channel) {
        jdbc.update("UPDATE transaction SET channel = ?, updated_at = now() WHERE id = ?", channel.name(), id);
    }

    /** R-031-11. */
    int repointAccount(UUID from, UUID into) {
        return jdbc.update("UPDATE transaction SET account_id = ?, updated_at = now() WHERE account_id = ?", into, from);
    }

    int repointMerchant(UUID from, UUID into) {
        return jdbc.update("UPDATE transaction SET merchant_id = ?, updated_at = now() WHERE merchant_id = ?", into, from);
    }

    /** Transactions holding evidence from this raw message (before it is reprocessed). */
    List<UUID> transactionsWithEvidenceFrom(String rawMessageId) {
        return jdbc.queryForList("""
                        SELECT DISTINCT e.transaction_id FROM transaction_evidence e
                        JOIN parsed_record p ON p.id = e.parsed_record_id WHERE p.raw_message_id = ?""",
                UUID.class, rawMessageId);
    }

    int deleteEvidenceFrom(String rawMessageId) {
        return jdbc.update("""
                DELETE FROM transaction_evidence e USING parsed_record p
                WHERE p.id = e.parsed_record_id AND p.raw_message_id = ?""", rawMessageId);
    }

    boolean hasAnyEvidence(UUID transactionId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM transaction_evidence WHERE transaction_id = ?)", Boolean.class,
                transactionId));
    }

    void delete(UUID transactionId) {
        jdbc.update("DELETE FROM transaction WHERE id = ?", transactionId);
    }

    void deleteAll() {
        jdbc.update("DELETE FROM transaction_evidence");
        jdbc.update("DELETE FROM transaction");
    }

    private static BigDecimal score(Method method) {
        return switch (method) {
            case FIRST, REF -> BigDecimal.ONE;
            case WINDOW -> new BigDecimal("0.900");
            case MANUAL -> null;
        };
    }

    private static Txn txn(ResultSet rs) throws SQLException {
        Set<Source> sources = EnumSet.noneOf(Source.class);
        Array array = rs.getArray("sources");
        if (array != null) {
            Arrays.stream((Object[]) array.getArray()).map(o -> Source.valueOf(o.toString())).forEach(sources::add);
        }
        Cand cand = new Cand(rs.getObject("id", UUID.class), rs.getLong("amount_paise"),
                Direction.valueOf(rs.getString("direction")), rs.getObject("account_id", UUID.class),
                Channel.valueOf(rs.getString("channel")), rs.getString("ref_no"),
                rs.getObject("txn_time", OffsetDateTime.class).toInstant(), Set.copyOf(sources));
        return new Txn(cand, rs.getObject("merchant_id", UUID.class));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
