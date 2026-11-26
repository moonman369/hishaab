package in.moonman.hishaab.query.internal;

import in.moonman.hishaab.query.TransactionQuery;
import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.Channel;
import in.moonman.hishaab.shared.Direction;
import in.moonman.hishaab.shared.Source;
import in.moonman.hishaab.shared.TimeConfig;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** SPEC-040. Read-only SQL over the tables other modules own (the query module is the read side). */
@Service
class JdbcTransactionQuery implements TransactionQuery {

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    JdbcTransactionQuery(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** A row plus what the cursor needs. */
    private record Row(Item item, String merchantKey, String note, UUID linkedTxnId) {
    }

    @Override
    @Transactional(readOnly = true)
    public Page list(Filter filter, Sort sort, int limit, String cursor) {
        Sort s = sort == null ? Sort.TIME_DESC : sort;
        TransactionSql.Query q = TransactionSql.list(filter, s, limit, cursor);
        List<Row> rows = jdbc.query(q.sql(), this::row, q.args().toArray());
        String next = null;
        if (rows.size() > limit) {
            rows = rows.subList(0, limit);
            Row last = rows.getLast();
            next = TransactionSql.cursorFor(s, last.item().txnTime().toInstant(), last.item().amountPaise(),
                    last.merchantKey(), last.item().id());
        }
        return new Page(rows.stream().map(Row::item).toList(), next);
    }

    @Override
    @Transactional(readOnly = true)
    public Detail get(UUID id) {
        Row r = jdbc.query(TransactionSql.SELECT + "\nWHERE t.id = ?", this::row, id).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND",
                        "transaction " + id + " not found"));
        List<Evidence> evidence = jdbc.query("""
                        SELECT e.id AS evidence_id, r.id, r.source, r.sender, r.received_at, r.body, e.match_method,
                               p.template_id
                        FROM transaction_evidence e
                        JOIN parsed_record p ON p.id = e.parsed_record_id
                        JOIN raw_message r ON r.id = p.raw_message_id
                        WHERE e.transaction_id = ? ORDER BY r.received_at, r.id""",
                (rs, n) -> new Evidence(rs.getObject("evidence_id", UUID.class), rs.getString("id"), Source.valueOf(rs.getString("source")),
                        rs.getString("sender"), rs.getObject("received_at", OffsetDateTime.class).toInstant(),
                        rs.getString("body"), rs.getString("match_method"), rs.getString("template_id")),
                id);
        LinkedTxn linked = r.linkedTxnId() == null ? null : jdbc.query("""
                        SELECT id, kind, amount_paise, direction, txn_time FROM transaction WHERE id = ?""",
                (rs, n) -> new LinkedTxn(rs.getObject("id", UUID.class), rs.getString("kind"),
                        rs.getLong("amount_paise"), Direction.valueOf(rs.getString("direction")),
                        ist(rs.getObject("txn_time", OffsetDateTime.class))),
                r.linkedTxnId()).stream().findFirst().orElse(null);
        // Your edits of this transaction and your answers to questions about it (R-034-5).
        List<HistoryEntry> history = jdbc.query("""
                        SELECT at, actor, action, before::text AS before, after::text AS after FROM audit_log
                        WHERE (entity = 'transaction' AND entity_id = ?)
                           OR (entity = 'review_item' AND entity_id IN
                               (SELECT id::text FROM review_item WHERE transaction_id = ?))
                        ORDER BY at, id""",
                (rs, n) -> new HistoryEntry(rs.getObject("at", OffsetDateTime.class).toInstant(),
                        rs.getString("actor"), rs.getString("action"), map(rs.getString("before")),
                        map(rs.getString("after"))),
                id.toString(), id);
        List<Part> parts = jdbc.query("""
                        SELECT t.id, t.amount_paise, t.note, c.id AS category_id, c.name AS category_name
                        FROM transaction t LEFT JOIN category c ON c.id = t.category_id
                        WHERE t.parent_txn_id = ? ORDER BY t.amount_paise DESC, t.id""",
                (rs, n) -> {
                    UUID category = rs.getObject("category_id", UUID.class);
                    return new Part(rs.getObject("id", UUID.class), rs.getLong("amount_paise"),
                            category == null ? null : new CategoryRef(category, rs.getString("category_name")),
                            rs.getString("note"));
                }, id);
        return new Detail(r.item(), r.note(), linked, evidence, history, parts);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(String text) {
        return text == null ? null : json.readValue(text, Map.class);
    }

    private Row row(ResultSet rs, int n) throws SQLException {
        UUID accountId = rs.getObject("account_id", UUID.class);
        UUID merchantId = rs.getObject("merchant_id", UUID.class);
        UUID categoryId = rs.getObject("category_id", UUID.class);
        List<Source> sources = new ArrayList<>();
        Array array = rs.getArray("sources");
        if (array != null) {
            for (Object o : (Object[]) array.getArray()) {
                sources.add(Source.valueOf(o.toString()));
            }
        }
        Item item = new Item(rs.getObject("id", UUID.class), rs.getLong("amount_paise"),
                Direction.valueOf(rs.getString("direction")), rs.getString("kind"), rs.getString("status"),
                ist(rs.getObject("txn_time", OffsetDateTime.class)),
                accountId == null ? null : new AccountRef(accountId, rs.getString("account_nickname")),
                merchantId == null ? null : new MerchantRef(merchantId, rs.getString("merchant_name"),
                        rs.getString("merchant_type")),
                categoryId == null ? null : new CategoryRef(categoryId, rs.getString("category_name")),
                rs.getString("category_source"), Channel.valueOf(rs.getString("channel")), rs.getString("ref_no"),
                sources, rs.getLong("open_review_count"), rs.getObject("parent_txn_id", UUID.class));
        return new Row(item, rs.getString("merchant_key"), rs.getString("note"),
                rs.getObject("linked_txn_id", UUID.class));
    }

    private static OffsetDateTime ist(OffsetDateTime t) {
        return t.toInstant().atZone(TimeConfig.IST).toOffsetDateTime();
    }
}
