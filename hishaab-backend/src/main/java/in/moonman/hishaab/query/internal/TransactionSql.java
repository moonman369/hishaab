package in.moonman.hishaab.query.internal;

import in.moonman.hishaab.query.TransactionQuery;
import in.moonman.hishaab.query.TransactionQuery.Filter;
import in.moonman.hishaab.query.TransactionQuery.Sort;
import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.Cursor;
import in.moonman.hishaab.shared.TimeConfig;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * SPEC-040: builds the list query as plain native SQL (no ORM, no jOOQ — recorded in §6). Pure: SQL text + bind
 * arguments; every filter is a bind parameter, never concatenated text.
 */
final class TransactionSql {

    static final int MAX_LIMIT = 200;
    static final int MAX_Q = 100;

    record Query(String sql, List<Object> args) {
    }

    static final String SELECT = """
            SELECT t.id, t.amount_paise, t.direction, t.kind, t.status, t.txn_time, t.channel, t.ref_no,
                   t.category_id, c.name AS category_name, t.category_source, t.note, t.linked_txn_id, t.parent_txn_id,
                   a.id AS account_id, a.nickname AS account_nickname,
                   m.id AS merchant_id, m.name AS merchant_name, m.type AS merchant_type,
                   lower(coalesce(m.name, '')) AS merchant_key,
                   ARRAY(SELECT DISTINCT e.source FROM transaction_evidence e WHERE e.transaction_id = t.id
                         ORDER BY e.source DESC) AS sources,
                   (SELECT count(*) FROM review_item r WHERE r.transaction_id = t.id AND r.status = 'OPEN')
                     AS open_review_count
            FROM transaction t
            LEFT JOIN account a ON a.id = t.account_id
            LEFT JOIN merchant m ON m.id = t.merchant_id
            LEFT JOIN category c ON c.id = t.category_id""";

    private TransactionSql() {
    }

    /** The page query: up to {@code limit + 1} rows (one extra tells whether there is a next page). */
    static Query list(Filter f, Sort sort, int limit, String cursor) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw invalid("limit must be 1-" + MAX_LIMIT);
        }
        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        filters(f == null ? Filter.none() : f, true, where, args);

        if (cursor != null && !cursor.isBlank()) {
            Cursor c = Cursor.decode(cursor);
            Object key = cursorKey(sort, c);
            where.add("(" + sortExpr(sort) + ", t.id) " + (descending(sort) ? "<" : ">") + " (?, ?)");
            args.add(key);
            args.add(uuid(c.id()));
        }
        String direction = descending(sort) ? " DESC" : " ASC";
        String sql = SELECT
                + (where.isEmpty() ? "" : "\nWHERE " + String.join("\n  AND ", where))
                + "\nORDER BY " + sortExpr(sort) + direction + ", t.id" + direction
                + "\nLIMIT ?";
        args.add(limit + 1);
        return new Query(sql, args);
    }

    /**
     * The WHERE clauses for a filter over {@code transaction t LEFT JOIN merchant m}. {@code withStatus=false}
     * leaves status out (the summary decides statuses itself, SPEC-041).
     */
    static void filters(Filter f, boolean withStatus, List<String> where, List<Object> args) {
        if (f.from() != null && f.to() != null && f.from().isAfter(f.to())) {
            throw invalid("'from' must not be after 'to'");
        }
        if (f.minPaise() != null && f.maxPaise() != null && f.minPaise() > f.maxPaise()) {
            throw invalid("'minPaise' must not be above 'maxPaise'");
        }
        if (f.from() != null) {
            where.add("t.txn_time >= ?");
            args.add(utc(f.from().atStartOfDay(TimeConfig.IST).toInstant()));
        }
        if (f.to() != null) {
            where.add("t.txn_time < ?"); // inclusive IST date: before the next day's midnight
            args.add(utc(f.to().plusDays(1).atStartOfDay(TimeConfig.IST).toInstant()));
        }
        if (f.direction() != null) {
            where.add("t.direction = ?");
            args.add(f.direction().name());
        }
        in(where, args, "t.kind", checked(f.kinds(), TransactionQuery.KINDS, "kind"));
        in(where, args, "t.account_id", f.accountIds());
        if (f.categoryIds() != null && !f.categoryIds().isEmpty()) {
            // AC-040-2: a category includes its subcategories (depth is at most 2, R-043-2).
            String marks = String.join(", ", f.categoryIds().stream().map(v -> "?").toList());
            where.add("t.category_id IN (SELECT id FROM category WHERE id IN (" + marks + ") OR parent_id IN ("
                    + marks + "))");
            List<UUID> ids = f.categoryIds().stream().sorted().toList();
            args.addAll(ids);
            args.addAll(ids);
        }
        in(where, args, "t.merchant_id", f.merchantIds());
        if (f.minPaise() != null) {
            where.add("t.amount_paise >= ?");
            args.add(f.minPaise());
        }
        if (f.maxPaise() != null) {
            where.add("t.amount_paise <= ?");
            args.add(f.maxPaise());
        }
        in(where, args, "t.channel", f.channels() == null ? null : f.channels().stream().map(Enum::name).toList());
        if (f.source() != null) {
            String sms = "EXISTS (SELECT 1 FROM transaction_evidence e WHERE e.transaction_id = t.id AND e.source = 'SMS')";
            String email = "EXISTS (SELECT 1 FROM transaction_evidence e WHERE e.transaction_id = t.id AND e.source = 'EMAIL')";
            where.add(switch (f.source()) {
                case SMS -> sms + " AND NOT " + email;
                case EMAIL -> email + " AND NOT " + sms;
                case BOTH -> sms + " AND " + email;
            });
        }
        if (withStatus) {
            Set<String> statuses = f.statuses() == null || f.statuses().isEmpty()
                ? TransactionQuery.DEFAULT_STATUSES : f.statuses();
            in(where, args, "t.status", checked(statuses, TransactionQuery.STATUSES, "status"));
        }
        in(where, args, "t.category_source", checked(f.categorySources(), TransactionQuery.CATEGORY_SOURCES,
                "categorySource"));
        if (f.q() != null && !f.q().isBlank()) {
            String q = f.q().strip();
            if (q.length() > MAX_Q) {
                throw invalid("q must be at most " + MAX_Q + " characters");
            }
            String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            where.add("(m.name ILIKE ? OR t.note ILIKE ? OR t.ref_no LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
        }
    }

    private static void in(List<String> where, List<Object> args, String column, Collection<?> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        where.add(column + " IN (" + String.join(", ", values.stream().map(v -> "?").toList()) + ")");
        args.addAll(values.stream().sorted(java.util.Comparator.comparing(Object::toString)).toList());
    }

    private static Collection<String> checked(Collection<String> values, Set<String> allowed, String name) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (!allowed.contains(v)) {
                throw invalid("'" + name + "' must be among " + new java.util.TreeSet<>(allowed));
            }
        }
        return values;
    }

    // ---- sorting and cursors (R-040-2) --------------------------------------------------------------------

    static String sortExpr(Sort sort) {
        return switch (sort) {
            case TIME_DESC, TIME_ASC -> "t.txn_time";
            case AMOUNT_DESC, AMOUNT_ASC -> "t.amount_paise";
            case MERCHANT_ASC -> "lower(coalesce(m.name, ''))";
        };
    }

    static boolean descending(Sort sort) {
        return sort == Sort.TIME_DESC || sort == Sort.AMOUNT_DESC;
    }

    /** The cursor names its sort, so a cursor from another sort is rejected instead of skipping rows. */
    /** @param merchantKey the row's {@code merchant_key} (lowercased by Postgres, so it compares exactly) */
    static String cursorFor(Sort sort, Instant txnTime, long amountPaise, String merchantKey, UUID id) {
        String value = switch (sort) {
            case TIME_DESC, TIME_ASC -> txnTime.toString();
            case AMOUNT_DESC, AMOUNT_ASC -> Long.toString(amountPaise);
            case MERCHANT_ASC -> merchantKey;
        };
        if (value.indexOf('\n') >= 0) {
            throw new IllegalStateException("sort key contains a newline"); // names are single-line (SPEC-030)
        }
        return new Cursor(sort.name() + "|" + value, id.toString()).encode();
    }

    private static Object cursorKey(Sort sort, Cursor c) {
        int bar = c.sortKey().indexOf('|');
        if (bar < 0 || !c.sortKey().substring(0, bar).equals(sort.name())) {
            throw new Cursor.InvalidCursorException();
        }
        String value = c.sortKey().substring(bar + 1);
        try {
            return switch (sort) {
                case TIME_DESC, TIME_ASC -> utc(Instant.parse(value));
                case AMOUNT_DESC, AMOUNT_ASC -> Long.parseLong(value);
                case MERCHANT_ASC -> value;
            };
        } catch (DateTimeParseException | NumberFormatException e) {
            throw new Cursor.InvalidCursorException();
        }
    }

    private static UUID uuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw new Cursor.InvalidCursorException();
        }
    }

    private static OffsetDateTime utc(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail);
    }
}
