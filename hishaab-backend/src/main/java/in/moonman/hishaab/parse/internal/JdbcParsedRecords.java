package in.moonman.hishaab.parse.internal;

import in.moonman.hishaab.parse.ParsedFields;
import in.moonman.hishaab.parse.ParsedMessage;
import in.moonman.hishaab.parse.ParsedRecords;
import in.moonman.hishaab.parse.ParsedMessage.AccountType;
import in.moonman.hishaab.parse.ParsedMessage.Bank;
import in.moonman.hishaab.parse.ParsedMessage.RecordType;
import in.moonman.hishaab.shared.Channel;
import in.moonman.hishaab.shared.Direction;
import in.moonman.hishaab.shared.Ids;
import in.moonman.hishaab.shared.Source;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcParsedRecords implements ParsedRecords {

    private final JdbcTemplate jdbc;

    JdbcParsedRecords(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public UUID save(String rawMessageId, ParsedMessage m) {
        UUID id = Ids.newId();
        ParsedFields f = m.fields();
        jdbc.update("""
                        INSERT INTO parsed_record (id, raw_message_id, template_id, template_version, parser, record_type,
                          amount_paise, direction, account_last4, channel, counterparty_raw, ref_no, txn_time,
                          balance_after_paise, confidence)
                        VALUES (?, ?, ?, ?, 'TEMPLATE', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                id, rawMessageId, m.templateId(), m.templateVersion(), m.recordType().name(), f.amountPaise(),
                f.direction().name(), f.accountLast4(), f.channel().name(), f.counterpartyRaw(), f.refNo(),
                OffsetDateTime.ofInstant(f.txnTime(), ZoneOffset.UTC), f.balanceAfterPaise(),
                BigDecimal.valueOf(m.confidence()));
        return id;
    }

    @Override
    @Transactional
    public UUID saveManual(String rawMessageId, Bank bank, AccountType accountType, ParsedFields f) {
        UUID id = Ids.newId();
        jdbc.update("""
                        INSERT INTO parsed_record (id, raw_message_id, parser, record_type, amount_paise, direction,
                          account_last4, channel, counterparty_raw, ref_no, txn_time, balance_after_paise, confidence,
                          bank, account_type)
                        VALUES (?, ?, 'MANUAL', 'TRANSACTION', ?, ?, ?, ?, ?, ?, ?, ?, 1.0, ?, ?)""",
                id, rawMessageId, f.amountPaise(), f.direction().name(), f.accountLast4(), f.channel().name(),
                f.counterpartyRaw(), f.refNo(), OffsetDateTime.ofInstant(f.txnTime(), ZoneOffset.UTC),
                f.balanceAfterPaise(), bank == null ? null : bank.name(), accountType == null ? null : accountType.name());
        return id;
    }

    @Override
    @Transactional
    public int deleteForRawMessage(String rawMessageId) {
        return jdbc.update("DELETE FROM parsed_record WHERE raw_message_id = ?", rawMessageId);
    }

    @Override
    @Transactional
    public int deleteAll() {
        return jdbc.update("DELETE FROM parsed_record");
    }

    /** Joins the message's source (read-only) and the template's bank/account type. */
    @Override
    @Transactional(readOnly = true)
    public Optional<StoredRecord> find(UUID parsedRecordId) {
        return jdbc.query("""
                        SELECT p.id, p.raw_message_id, p.record_type, p.amount_paise, p.direction, p.account_last4,
                               p.channel, p.counterparty_raw, p.ref_no, p.txn_time, p.balance_after_paise, r.source,
                               coalesce(t.bank, p.bank) AS bank, coalesce(t.account_type, p.account_type) AS account_type
                        FROM parsed_record p
                        JOIN raw_message r ON r.id = p.raw_message_id
                        LEFT JOIN parse_template t ON t.id = p.template_id AND t.version = p.template_version
                        WHERE p.id = ?""",
                (rs, n) -> new StoredRecord(
                        rs.getObject("id", UUID.class),
                        rs.getString("raw_message_id"),
                        Source.valueOf(rs.getString("source")),
                        RecordType.valueOf(rs.getString("record_type")),
                        rs.getString("bank") == null ? null : Bank.valueOf(rs.getString("bank")),
                        rs.getString("account_type") == null ? null : AccountType.valueOf(rs.getString("account_type")),
                        new ParsedFields(
                                rs.getLong("amount_paise"),
                                Direction.valueOf(rs.getString("direction")),
                                rs.getString("account_last4"),
                                Channel.valueOf(rs.getString("channel")),
                                rs.getString("counterparty_raw"),
                                rs.getString("ref_no"),
                                rs.getObject("txn_time", OffsetDateTime.class).toInstant(),
                                rs.getObject("balance_after_paise", Long.class))),
                parsedRecordId).stream().findFirst();
    }
}
