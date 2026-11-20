package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.match.AccountService;
import in.moonman.hishaab.match.AccountService.AccountRef;
import in.moonman.hishaab.match.MerchantService;
import in.moonman.hishaab.match.MerchantService.MerchantRef;
import in.moonman.hishaab.match.TransactionCreated;
import in.moonman.hishaab.match.TransactionUpdated;
import in.moonman.hishaab.match.internal.MatchDecider.AmbiguousRecord;
import in.moonman.hishaab.match.internal.MatchDecider.Attach;
import in.moonman.hishaab.match.internal.MatchDecider.Cand;
import in.moonman.hishaab.match.internal.MatchDecider.Create;
import in.moonman.hishaab.match.internal.MatchDecider.Decision;
import in.moonman.hishaab.match.internal.MatchDecider.EmailOnly;
import in.moonman.hishaab.match.internal.MatchDecider.Method;
import in.moonman.hishaab.match.internal.MatchDecider.Rec;
import in.moonman.hishaab.parse.ParsedFields;
import in.moonman.hishaab.parse.ParsedMessage.RecordType;
import in.moonman.hishaab.parse.ParsedRecords;
import in.moonman.hishaab.parse.ParsedRecords.StoredRecord;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.review.ReviewService.OpenItem;
import in.moonman.hishaab.review.ReviewService.OpenReview;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.settings.SettingsService;
import in.moonman.hishaab.shared.Channel;
import in.moonman.hishaab.shared.Direction;
import in.moonman.hishaab.shared.Source;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * SPEC-031: turns one parsed record into a transaction, extra evidence, or a review question. Runs inside the
 * per-message processing transaction and under the processing lock (SPEC-015), so matching is serialized; the
 * unique indexes are the backstop (R-031-7).
 */
@Component
class Matcher {

    private static final Logger log = LoggerFactory.getLogger(Matcher.class);

    private final ParsedRecords parsedRecords;
    private final TransactionStore store;
    private final AccountService accounts;
    private final MerchantService merchants;
    private final ReviewService review;
    private final SettingsService settings;
    private final ApplicationEventPublisher events;

    Matcher(ParsedRecords parsedRecords, TransactionStore store, AccountService accounts, MerchantService merchants,
            ReviewService review, SettingsService settings, ApplicationEventPublisher events) {
        this.parsedRecords = parsedRecords;
        this.store = store;
        this.accounts = accounts;
        this.merchants = merchants;
        this.review = review;
        this.settings = settings;
        this.events = events;
    }

    void match(UUID parsedRecordId) {
        StoredRecord r = parsedRecords.find(parsedRecordId)
                .orElseThrow(() -> new IllegalStateException("parsed record " + parsedRecordId + " not found"));
        if (r.recordType() != RecordType.TRANSACTION) {
            return; // R-031-8: fund-house allotments are for SPEC-046, never transactions
        }
        if (store.hasEvidence(r.id())) {
            return; // AC-031-7: already matched
        }
        Rec rec = rec(r, accountFor(r));
        Decision decision = decide(rec);

        switch (decision) {
            case Attach a -> {
                attach(a.transactionId(), r, rec, a.method());
                if (r.source() == Source.SMS) {
                    sweepEmailOnly(a.transactionId()); // R-031-10
                }
            }
            case Create c -> {
                UUID txnId = create(r, rec, c.pending());
                if (c.pending()) {
                    review.open(new OpenReview(ReviewType.AMBIGUOUS_MATCH, ambiguousKey(r.rawMessageId()),
                            Map.of("transactionId", txnId.toString(), "candidateIds", ids(c.candidateIds())),
                            r.rawMessageId(), txnId));
                }
                sweepEmailOnly(txnId); // R-031-10 (Create only happens for SMS)
            }
            case EmailOnly e -> review.open(new OpenReview(ReviewType.EMAIL_ONLY, emailOnlyKey(r.rawMessageId()),
                    Map.of("parsedRecordId", r.id().toString(), "rawMessageId", r.rawMessageId(),
                            "candidateIds", List.of()),
                    r.rawMessageId(), null));
            case AmbiguousRecord a -> review.open(new OpenReview(ReviewType.AMBIGUOUS_MATCH,
                    ambiguousKey(r.rawMessageId()),
                    Map.of("parsedRecordId", r.id().toString(), "candidateIds", ids(a.candidateIds()),
                            "reason", a.reason()),
                    r.rawMessageId(), null));
        }
        log.debug("event=record_matched parsedRecordId={} decision={}", r.id(), decision.getClass().getSimpleName());
    }

    private Decision decide(Rec rec) {
        Duration window = Duration.ofMinutes(settings.matchSmsEmailWindowMinutes());
        Optional<Cand> refHit = rec.refNo() == null ? Optional.empty() : store.findByRef(rec.refNo(), rec.direction());
        List<Cand> pool = rec.accountId() == null ? List.of()
                : store.windowPool(rec.accountId(), rec.amountPaise(), rec.direction(), rec.txnTime(), window);
        return MatchDecider.decide(rec, refHit, pool, window);
    }

    /** SMS may create the account (R-030-1); an email only looks it up (it must not create anything, R-031-9). */
    private UUID accountFor(StoredRecord r) {
        Optional<AccountRef> account = r.source() == Source.SMS
                ? accounts.resolve(r.bank(), r.fields().accountLast4(), r.accountType())
                : accounts.find(r.bank(), r.fields().accountLast4());
        return account.map(AccountRef::id).orElse(null);
    }

    private UUID create(StoredRecord r, Rec rec, boolean pending) {
        ParsedFields f = r.fields();
        UUID merchantId = f.counterpartyRaw() == null ? null
                : merchants.resolve(f.counterpartyRaw()).map(MerchantRef::id).orElse(null);
        String kind = f.direction() == Direction.DR ? "SPEND" : "INCOME"; // R-031-6; SPEC-032 may change it
        UUID txnId = store.insert(f.amountPaise(), f.direction(), f.txnTime(), rec.accountId(), merchantId,
                f.channel(), kind, pending ? "PENDING" : "CONFIRMED", f.refNo());
        store.addEvidence(txnId, r.id(), r.source(), Method.FIRST);
        events.publishEvent(new TransactionCreated(txnId));
        return txnId;
    }

    /** Adds evidence and fills only empty fields (R-031-4). */
    private void attach(UUID txnId, StoredRecord r, Rec rec, Method method) {
        store.addEvidence(txnId, r.id(), r.source(), method);
        TransactionStore.Txn t = store.get(txnId).orElseThrow();
        ParsedFields f = r.fields();
        if (t.cand().refNo() == null && f.refNo() != null) {
            if (store.refTakenByOther(f.refNo(), f.direction(), txnId)) {
                // Another transaction already holds this ref. Merging them is a decision for SPEC-033 review (R-031-5).
                log.warn("event=ref_fill_skipped transactionId={} reason=ref_held_by_other_transaction", txnId);
            } else {
                store.setRef(txnId, f.refNo());
            }
        }
        if (t.cand().accountId() == null && rec.accountId() != null) {
            store.setAccount(txnId, rec.accountId());
        }
        if (t.merchantId() == null && f.counterpartyRaw() != null) {
            merchants.resolve(f.counterpartyRaw()).ifPresent(m -> store.setMerchant(txnId, m.id()));
        }
        if (t.cand().channel() == Channel.OTHER && f.channel() != Channel.OTHER) {
            store.setChannel(txnId, f.channel());
        }
        events.publishEvent(new TransactionUpdated(txnId));
    }

    /**
     * R-031-10: after an SMS created or extended {@code txnId}, emails waiting as EMAIL_ONLY that now match it are
     * attached and their review items AUTO_CLOSED. An email still never creates anything here.
     */
    private void sweepEmailOnly(UUID txnId) {
        Optional<TransactionStore.Txn> current = store.get(txnId);
        if (current.isEmpty()) {
            return; // merged away by a replayed answer (SPEC-034) while this record was being matched
        }
        Cand t = current.get().cand();
        Duration window = Duration.ofMinutes(settings.matchSmsEmailWindowMinutes());
        for (OpenItem item : review.findOpen(ReviewType.EMAIL_ONLY)) {
            Object recordId = item.payload().get("parsedRecordId");
            if (recordId == null) {
                continue;
            }
            Optional<StoredRecord> found = parsedRecords.find(UUID.fromString(recordId.toString()));
            if (found.isEmpty() || store.hasEvidence(found.get().id())) {
                continue;
            }
            StoredRecord email = found.get();
            ParsedFields f = email.fields();
            boolean plausible = f.amountPaise() == t.amountPaise() && f.direction() == t.direction()
                    && ((f.refNo() != null && f.refNo().equals(t.refNo()))
                    || Duration.between(f.txnTime(), t.txnTime()).abs().compareTo(window) <= 0);
            if (!plausible) {
                continue;
            }
            Rec rec = rec(email, accountFor(email));
            if (decide(rec) instanceof Attach a) {
                attach(a.transactionId(), email, rec, a.method());
                review.autoClose(item.dedupKey());
            }
        }
    }

    private static Rec rec(StoredRecord r, UUID accountId) {
        ParsedFields f = r.fields();
        return new Rec(r.source(), f.amountPaise(), f.direction(), accountId, f.channel(), f.refNo(), f.txnTime());
    }

    /** Dedup keys use the raw message id: stable across rebuilds, so a stored answer can be replayed (SPEC-034). */
    static String emailOnlyKey(String rawMessageId) {
        return "EMAIL_ONLY:" + rawMessageId;
    }

    static String ambiguousKey(String rawMessageId) {
        return "AMBIGUOUS_MATCH:" + rawMessageId;
    }

    // ---- operations used by review answers (SPEC-033) -----------------------------------------------------

    StoredRecord record(UUID parsedRecordId) {
        return parsedRecords.find(parsedRecordId)
                .orElseThrow(() -> new IllegalStateException("parsed record " + parsedRecordId + " not found"));
    }

    boolean isMatched(UUID parsedRecordId) {
        return store.hasEvidence(parsedRecordId);
    }

    /** Your answer "separate payment" / "add it": a CONFIRMED transaction from the record (MANUAL evidence). */
    UUID createConfirmedFrom(UUID parsedRecordId) {
        StoredRecord r = record(parsedRecordId);
        UUID accountId = accounts.resolve(r.bank(), r.fields().accountLast4(), r.accountType())
                .map(AccountRef::id).orElse(null); // an explicit answer may create the account
        ParsedFields f = r.fields();
        String ref = f.refNo() != null && store.findByRef(f.refNo(), f.direction()).isPresent() ? null : f.refNo();
        UUID merchantId = f.counterpartyRaw() == null ? null
                : merchants.resolve(f.counterpartyRaw()).map(MerchantRef::id).orElse(null);
        UUID txnId = store.insert(f.amountPaise(), f.direction(), f.txnTime(), accountId, merchantId, f.channel(),
                f.direction() == Direction.DR ? "SPEND" : "INCOME", "CONFIRMED", ref);
        store.addEvidence(txnId, r.id(), r.source(), Method.MANUAL);
        events.publishEvent(new TransactionCreated(txnId));
        return txnId;
    }

    /** Your answer "this message belongs to that transaction" (MANUAL evidence; fills only empty fields). */
    void attachManually(UUID parsedRecordId, UUID txnId) {
        StoredRecord r = record(parsedRecordId);
        UUID accountId = accounts.find(r.bank(), r.fields().accountLast4()).map(AccountRef::id).orElse(null);
        attach(txnId, r, rec(r, accountId), Method.MANUAL);
    }

    /** AC-033-2: moves the evidence of one transaction to another, fills empty fields, deletes the first. */
    void merge(UUID fromTxnId, UUID intoTxnId, UUID resolvingItemId) {
        TransactionStore.Txn from = store.get(fromTxnId).orElseThrow();
        TransactionStore.Txn into = store.get(intoTxnId).orElseThrow();
        store.moveEvidence(fromTxnId, intoTxnId);
        String ref = from.cand().refNo();
        if (ref != null) {
            store.setRef(fromTxnId, null); // free the (ref, direction) slot before giving it to the survivor
            if (into.cand().refNo() == null) {
                store.setRef(intoTxnId, ref);
            }
        }
        if (into.cand().accountId() == null && from.cand().accountId() != null) {
            store.setAccount(intoTxnId, from.cand().accountId());
        }
        if (into.merchantId() == null && from.merchantId() != null) {
            store.setMerchant(intoTxnId, from.merchantId());
        }
        if (into.cand().channel() == Channel.OTHER && from.cand().channel() != Channel.OTHER) {
            store.setChannel(intoTxnId, from.cand().channel());
        }
        review.deleteOpenForTransaction(fromTxnId, resolvingItemId);
        store.delete(fromTxnId);
        confirmIfSettled(intoTxnId, resolvingItemId);
        events.publishEvent(new TransactionUpdated(intoTxnId));
    }

    /** R-033-3: a PENDING transaction with no other open question becomes CONFIRMED. */
    void confirmIfSettled(UUID txnId, UUID resolvingItemId) {
        if (store.isPending(txnId) && review.openCountForTransaction(txnId, resolvingItemId) == 0) {
            store.setStatus(txnId, "CONFIRMED");
            events.publishEvent(new TransactionUpdated(txnId));
        }
    }

    Optional<TransactionStore.Txn> transaction(UUID txnId) {
        return store.get(txnId);
    }

    boolean isHidden(UUID txnId) {
        return store.isHidden(txnId);
    }

    /** Anchor raw message → the transaction holding its evidence today (after rebuilds). */
    Optional<UUID> transactionForAnchor(String anchorRawMessageId) {
        return anchorRawMessageId == null ? Optional.empty() : store.transactionWithEvidenceFrom(anchorRawMessageId);
    }

    /** The earliest raw message among a transaction's evidence: its stable identity across rebuilds (R-034-1). */
    String anchorOf(UUID txnId) {
        return store.anchorRawMessageId(txnId).orElse(null);
    }

    private static List<String> ids(List<UUID> ids) {
        return ids.stream().map(UUID::toString).toList();
    }
}
