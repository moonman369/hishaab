package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.match.TransactionUpdated;
import in.moonman.hishaab.shared.Ids;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * How each field edit is applied to today's transactions (SPEC-034/042). Used when you make the edit, when a
 * rebuild replays it, and when you re-apply an orphaned edit. Callers own the transaction boundary.
 */
@Component
class OverrideAppliers {

    /** Fields with an applier. {@code MANUAL_FIELDS} comes with manual transactions (balance-gap answers). */
    static final Set<String> APPLIED_FIELDS = Set.of("NOTE", "HIDE", "KIND", "CATEGORY", "SPLIT", "MERGE_WITH",
            "UNMERGE");

    /** Applied (possibly nothing to do), or why the edit no longer fits today's data. */
    record Outcome(boolean applied, String orphanReason) {
        static final Outcome APPLIED = new Outcome(true, null);

        static Outcome orphan(String reason) {
            return new Outcome(false, reason);
        }
    }

    /** One split part as stored in the {@code SPLIT} override. */
    record Part(long amountPaise, UUID categoryId, String note) {
    }

    static final String NO_TRANSACTION = "NO_TRANSACTION_FOR_ANCHOR";

    private final JdbcTemplate jdbc;
    private final TransactionStore store;
    private final Matcher matcher;
    private final ApplicationEventPublisher events;

    OverrideAppliers(JdbcTemplate jdbc, TransactionStore store, Matcher matcher, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.store = store;
        this.matcher = matcher;
        this.events = events;
    }

    Outcome apply(String field, String anchor, Map<String, Object> value) {
        Optional<UUID> found = store.transactionWithEvidenceFrom(anchor);
        if (found.isEmpty()) {
            return Outcome.orphan(NO_TRANSACTION);
        }
        UUID txn = found.get();
        switch (field) {
            case "NOTE" -> store.setNote(txn, value.get("note") == null ? null : value.get("note").toString());
            case "HIDE" -> store.setStatus(txn, Boolean.TRUE.equals(value.get("hidden")) ? "HIDDEN" : "CONFIRMED");
            case "KIND" -> store.setKindByUser(txn, String.valueOf(value.get("kind")));
            case "CATEGORY" -> {
                UUID category = uuid(value.get("categoryId"));
                if (category == null || !categoryExists(category)) {
                    return Outcome.orphan("CATEGORY_NOT_FOUND");
                }
                setUserCategory(txn, category);
            }
            case "SPLIT" -> {
                List<Part> parts = parts(value);
                long sum = parts.stream().mapToLong(Part::amountPaise).sum();
                if (parts.size() < 2 || sum != amount(txn)) {
                    return Outcome.orphan("SPLIT_NO_LONGER_FITS"); // the transaction's amount changed
                }
                split(txn, parts);
            }
            case "MERGE_WITH" -> {
                Optional<UUID> into = store.transactionWithEvidenceFrom(String.valueOf(value.get("intoAnchorRawMessageId")));
                if (into.isEmpty()) {
                    return Outcome.orphan(NO_TRANSACTION);
                }
                if (!into.get().equals(txn)) {
                    if (!sameAmountAndDirection(txn, into.get())) {
                        return Outcome.orphan("MERGE_NO_LONGER_FITS");
                    }
                    matcher.merge(txn, into.get(), null);
                }
            }
            case "UNMERGE" -> {
                Optional<UUID> rest = store.transactionWithEvidenceFrom(String.valueOf(value.get("fromRawMessageId")));
                if (rest.isEmpty()) {
                    return Outcome.orphan(NO_TRANSACTION);
                }
                if (rest.get().equals(txn)) { // joined again (e.g. by a rebuild): take them apart again
                    separate(txn, recordsOf(txn, strings(value.get("rawMessageIds"))));
                }
            }
            default -> {
                return Outcome.orphan("NO_APPLIER");
            }
        }
        if (!"MERGE_WITH".equals(field) && !"UNMERGE".equals(field)) {
            events.publishEvent(new TransactionUpdated(txn));
        }
        return Outcome.APPLIED;
    }

    // ---- the operations, shared with TransactionEditor -----------------------------------------------------

    void setUserCategory(UUID txn, UUID category) {
        jdbc.update("""
                UPDATE transaction SET category_id = ?, category_source = 'USER', ai_confidence = NULL,
                       ai_model_version = NULL, updated_at = now()
                WHERE id = ?""", category, txn);
    }

    /**
     * R-042-3: the parts become child rows (your categories, {@code CONFIRMED}); the parent is hidden. A new split
     * replaces the old parts. Parts are not "new transactions": no kind or instalment rules run on them.
     */
    List<UUID> split(UUID parent, List<Part> parts) {
        jdbc.update("DELETE FROM transaction WHERE parent_txn_id = ?", parent);
        Map<String, Object> p = jdbc.queryForMap(
                "SELECT direction, txn_time, account_id, merchant_id, channel, kind FROM transaction WHERE id = ?", parent);
        List<UUID> children = new ArrayList<>();
        for (Part part : parts) {
            UUID id = Ids.newId();
            boolean categorised = part.categoryId() != null && categoryExists(part.categoryId());
            jdbc.update("""
                            INSERT INTO transaction (id, amount_paise, direction, txn_time, account_id, merchant_id,
                                                     channel, kind, status, category_id, category_source, note,
                                                     parent_txn_id)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'CONFIRMED', ?, ?, ?, ?)""",
                    id, part.amountPaise(), p.get("direction"), p.get("txn_time"), p.get("account_id"),
                    p.get("merchant_id"), p.get("channel"), p.get("kind"), categorised ? part.categoryId() : null,
                    categorised ? "USER" : "NONE", part.note(), parent);
            children.add(id);
        }
        store.setStatus(parent, "HIDDEN");
        return children;
    }

    /** Moves these records' evidence out of {@code txn} into one new transaction. @return the new transaction */
    UUID separate(UUID txn, List<UUID> parsedRecordIds) {
        if (parsedRecordIds.isEmpty()) {
            return null;
        }
        String marks = String.join(", ", parsedRecordIds.stream().map(x -> "?").toList());
        List<Object> args = new ArrayList<>(List.of(txn));
        args.addAll(parsedRecordIds);
        jdbc.update("DELETE FROM transaction_evidence WHERE transaction_id = ? AND parsed_record_id IN (" + marks + ")",
                args.toArray());
        UUID created = matcher.createConfirmedFrom(parsedRecordIds.getFirst());
        for (UUID record : parsedRecordIds.subList(1, parsedRecordIds.size())) {
            matcher.attachManually(record, created);
        }
        events.publishEvent(new TransactionUpdated(txn));
        return created;
    }

    /** The parsed records of {@code txn}'s evidence that come from these raw messages, oldest message first. */
    List<UUID> recordsOf(UUID txn, List<String> rawMessageIds) {
        if (rawMessageIds.isEmpty()) {
            return List.of();
        }
        String marks = String.join(", ", rawMessageIds.stream().map(x -> "?").toList());
        List<Object> args = new ArrayList<>(List.of(txn));
        args.addAll(rawMessageIds);
        return jdbc.queryForList("""
                SELECT p.id FROM transaction_evidence e JOIN parsed_record p ON p.id = e.parsed_record_id
                JOIN raw_message r ON r.id = p.raw_message_id
                WHERE e.transaction_id = ? AND r.id IN (""" + marks + ") ORDER BY r.received_at, r.id",
                UUID.class, args.toArray());
    }

    boolean sameAmountAndDirection(UUID a, UUID b) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT x.amount_paise = y.amount_paise AND x.direction = y.direction
                FROM transaction x, transaction y WHERE x.id = ? AND y.id = ?""", Boolean.class, a, b));
    }

    boolean categoryExists(UUID category) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM category WHERE id = ?)",
                Boolean.class, category));
    }

    private long amount(UUID txn) {
        return jdbc.queryForObject("SELECT amount_paise FROM transaction WHERE id = ?", Long.class, txn);
    }

    @SuppressWarnings("unchecked")
    static List<Part> parts(Map<String, Object> value) {
        List<Part> parts = new ArrayList<>();
        if (value.get("parts") instanceof List<?> list) {
            for (Object o : list) {
                Map<String, Object> m = (Map<String, Object>) o;
                parts.add(new Part(((Number) m.get("amountPaise")).longValue(), uuid(m.get("categoryId")),
                        m.get("note") == null ? null : m.get("note").toString()));
            }
        }
        return parts;
    }

    static List<String> strings(Object v) {
        return v instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }

    private static UUID uuid(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return UUID.fromString(v.toString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
