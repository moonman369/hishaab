package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.match.OverrideService.Field;
import in.moonman.hishaab.match.TransactionEditor;
import in.moonman.hishaab.match.TransactionUpdated;
import in.moonman.hishaab.match.internal.OverrideAppliers.Part;
import in.moonman.hishaab.shared.ApiException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** SPEC-042. Each method records the override first (it needs the anchor before evidence moves), then applies. */
@Service
class DefaultTransactionEditor implements TransactionEditor {

    private static final Logger log = LoggerFactory.getLogger(DefaultTransactionEditor.class);
    private static final Set<String> KINDS = Set.of("SPEND", "INCOME", "TRANSFER", "REFUND", "CC_PAYMENT", "REVERSAL",
            "INVESTMENT");
    private static final int MAX_NOTE = 500;
    private static final int MAX_PARTS = 20;

    private final JdbcTemplate jdbc;
    private final TransactionStore store;
    private final JdbcOverrideService overrides;
    private final OverrideAppliers appliers;
    private final Matcher matcher;
    private final ApplicationEventPublisher events;

    DefaultTransactionEditor(JdbcTemplate jdbc, TransactionStore store, JdbcOverrideService overrides,
                             OverrideAppliers appliers, Matcher matcher, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.store = store;
        this.overrides = overrides;
        this.appliers = appliers;
        this.matcher = matcher;
        this.events = events;
    }

    @Override
    @Transactional
    public void setKind(UUID id, String kind) {
        requireEditable(id);
        if (kind == null || !KINDS.contains(kind)) {
            throw invalid("'kind' must be one of " + new java.util.TreeSet<>(KINDS));
        }
        overrides.record(id, Field.KIND, Map.of("kind", kind));
        store.setKindByUser(id, kind);
        events.publishEvent(new TransactionUpdated(id));
    }

    @Override
    @Transactional
    public void setNote(UUID id, String note) {
        requireEditable(id);
        String clean = note == null || note.isBlank() ? null : note.strip();
        if (clean != null && clean.length() > MAX_NOTE) {
            throw invalid("note must be at most " + MAX_NOTE + " characters");
        }
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("note", clean);
        overrides.record(id, Field.NOTE, value);
        store.setNote(id, clean);
    }

    @Override
    @Transactional
    public void setHidden(UUID id, boolean hidden) {
        requireEditable(id);
        if (!hidden && hasParts(id)) {
            throw new ApiException(HttpStatus.CONFLICT, "SPLIT_PARENT",
                    "a split transaction stays hidden; its parts count instead");
        }
        overrides.record(id, Field.HIDE, Map.of("hidden", hidden));
        store.setStatus(id, hidden ? "HIDDEN" : "CONFIRMED");
        events.publishEvent(new TransactionUpdated(id));
    }

    @Override
    @Transactional
    public List<UUID> split(UUID id, List<SplitPart> parts) {
        requireEditable(id);
        if (parts == null || parts.size() < 2 || parts.size() > MAX_PARTS) {
            throw invalid("a split needs 2-" + MAX_PARTS + " parts");
        }
        long amount = jdbc.queryForObject("SELECT amount_paise FROM transaction WHERE id = ?", Long.class, id);
        long sum = 0;
        List<Map<String, Object>> stored = new ArrayList<>();
        List<Part> applied = new ArrayList<>();
        for (SplitPart p : parts) {
            if (p.amountPaise() <= 0) {
                throw invalid("every part must be above 0");
            }
            if (p.categoryId() != null && !appliers.categoryExists(p.categoryId())) {
                throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "category " + p.categoryId() + " not found");
            }
            String note = p.note() == null || p.note().isBlank() ? null : p.note().strip();
            if (note != null && note.length() > MAX_NOTE) {
                throw invalid("part notes must be at most " + MAX_NOTE + " characters");
            }
            sum = Math.addExact(sum, p.amountPaise());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("amountPaise", p.amountPaise());
            m.put("categoryId", p.categoryId() == null ? null : p.categoryId().toString());
            m.put("note", note);
            stored.add(m);
            applied.add(new Part(p.amountPaise(), p.categoryId(), note));
        }
        if (sum != amount) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SPLIT_SUM_MISMATCH",
                    "parts add up to " + sum + " paise, the transaction is " + amount);
        }
        overrides.record(id, Field.SPLIT, Map.of("parts", stored));
        List<UUID> children = appliers.split(id, applied);
        log.info("event=transaction_split transactionId={} parts={}", id, children.size());
        return children;
    }

    @Override
    @Transactional
    public UUID merge(UUID a, UUID b) {
        requireEditable(a);
        requireEditable(b);
        if (a.equals(b)) {
            throw invalid("pick two different transactions");
        }
        if (hasParts(a) || hasParts(b)) {
            throw new ApiException(HttpStatus.CONFLICT, "MERGE_NOT_ALLOWED", "split transactions cannot be merged");
        }
        if (!appliers.sameAmountAndDirection(a, b)) {
            throw new ApiException(HttpStatus.CONFLICT, "MERGE_MISMATCH",
                    "only transactions with the same direction and amount can be merged");
        }
        String anchorA = anchor(a);
        String anchorB = anchor(b);
        boolean aFirst = receivedAt(anchorA).compareTo(receivedAt(anchorB)) <= 0;
        UUID into = aFirst ? a : b;
        UUID from = aFirst ? b : a;
        overrides.record(from, Field.MERGE_WITH, Map.of("intoAnchorRawMessageId", aFirst ? anchorA : anchorB));
        matcher.merge(from, into, null);
        log.info("event=transactions_merged into={} from={}", into, from);
        return into;
    }

    @Override
    @Transactional
    public UUID unmerge(UUID id, List<UUID> evidenceIds) {
        requireEditable(id);
        List<Map<String, Object>> evidence = jdbc.queryForList("""
                SELECT e.id, e.parsed_record_id, r.id AS raw_id FROM transaction_evidence e
                JOIN parsed_record p ON p.id = e.parsed_record_id JOIN raw_message r ON r.id = p.raw_message_id
                WHERE e.transaction_id = ? ORDER BY r.received_at, r.id""", id);
        if (evidenceIds == null || evidenceIds.isEmpty()) {
            throw invalid("'evidenceIds' is required");
        }
        List<String> moved = new ArrayList<>();
        List<String> kept = new ArrayList<>();
        List<UUID> records = new ArrayList<>();
        for (Map<String, Object> e : evidence) {
            if (evidenceIds.contains((UUID) e.get("id"))) {
                moved.add((String) e.get("raw_id"));
                records.add((UUID) e.get("parsed_record_id"));
            } else {
                kept.add((String) e.get("raw_id"));
            }
        }
        if (moved.size() != Set.copyOf(evidenceIds).size()) {
            throw invalid("every evidence id must belong to this transaction");
        }
        if (kept.isEmpty()) {
            throw invalid("keep at least one message on the transaction");
        }
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("rawMessageIds", moved);
        value.put("fromRawMessageId", kept.getFirst());
        overrides.recordOn(moved.getFirst(), id, Field.UNMERGE, value);
        UUID created = appliers.separate(id, records);
        log.info("event=transaction_unmerged from={} into={} messages={}", id, created, moved.size());
        return created;
    }

    @Override
    @Transactional(readOnly = true)
    public void requireEditable(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT parent_txn_id FROM transaction WHERE id = ?", id);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND", "transaction " + id + " not found");
        }
        if (rows.getFirst().get("parent_txn_id") != null) {
            throw new ApiException(HttpStatus.CONFLICT, "SPLIT_PART",
                    "this is part of a split; change the split of transaction " + rows.getFirst().get("parent_txn_id"));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> merchantOf(UUID id) {
        return jdbc.queryForList("SELECT merchant_id FROM transaction WHERE id = ? AND merchant_id IS NOT NULL",
                UUID.class, id).stream().findFirst();
    }

    private boolean hasParts(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM transaction WHERE parent_txn_id = ?)", Boolean.class, id));
    }

    private String anchor(UUID id) {
        return store.anchorRawMessageId(id).orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "NO_ANCHOR",
                "transaction " + id + " has no source message"));
    }

    private java.time.OffsetDateTime receivedAt(String rawId) {
        return jdbc.queryForObject("SELECT received_at FROM raw_message WHERE id = ?", java.time.OffsetDateTime.class,
                rawId);
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail);
    }
}
