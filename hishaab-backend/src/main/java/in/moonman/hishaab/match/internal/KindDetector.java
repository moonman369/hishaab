package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.match.TransactionUpdated;
import in.moonman.hishaab.match.internal.KindStore.KindTxn;
import in.moonman.hishaab.parse.ParsedMessage.AccountType;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.review.ReviewService.OpenReview;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.shared.Direction;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * SPEC-032: stops card bill payments, own transfers, reversals and refunds from inflating totals. Runs when a
 * transaction is created; every rule also looks the other way in time, so the pair forms whichever side arrives
 * second. One automatic match → kinds set; several, or a telling message with no partner → UNKNOWN_KIND question
 * (R-032-5, H-9). Only touches AUTO kinds (R-032-6) and never INVESTMENT (R-032-7).
 */
@Component
class KindDetector {

    private static final Logger log = LoggerFactory.getLogger(KindDetector.class);

    private final KindStore kinds;
    private final TransactionStore store;
    private final ReviewService review;
    private final ApplicationEventPublisher events;

    KindDetector(KindStore kinds, TransactionStore store, ReviewService review, ApplicationEventPublisher events) {
        this.kinds = kinds;
        this.store = store;
        this.review = review;
        this.events = events;
    }

    void detect(UUID txnId) {
        Optional<KindTxn> loaded = kinds.get(txnId);
        if (loaded.isEmpty() || !loaded.get().isOpenForRules()) {
            return;
        }
        KindTxn t = loaded.get();
        String text = kinds.text(t.id());
        // Refund before card payment: a merchant refund credited to a credit card is a refund, not a bill payment.
        if (reversal(t, text) || refund(t, text) || ccPayment(t, text) || transfer(t, text)) {
            return;
        }
        // A debit can also be the missing partner of an earlier refund question.
        if (t.direction() == Direction.DR) {
            refundsWaitingForThisDebit(t);
        }
    }

    // ---- R-032-3 reversal ------------------------------------------------------------------------------

    private boolean reversal(KindTxn t, String text) {
        if (t.refNo() != null) {
            Optional<KindTxn> other = kinds.byRef(t.refNo(), opposite(t.direction()))
                    .filter(o -> t.accountId() != null && t.accountId().equals(o.accountId())); // same account only
            if (other.isPresent()) {
                KindTxn o = other.get();
                if (!o.isOpenForRules()) {
                    return false;
                }
                if (o.amountPaise() != t.amountPaise()) {
                    ask(t, List.of(o.id()), "SAME_REF_DIFFERENT_AMOUNT");
                    return true;
                }
                pair(t, o, "REVERSAL", true);
                return true;
            }
        }
        if (t.accountId() == null) {
            return false;
        }
        if (t.direction() == Direction.CR && KindRules.saysReversal(text)) {
            List<KindTxn> debits = kinds.candidates(t, t.amountPaise(), null,
                    t.txnTime().minus(KindRules.REVERSAL_WINDOW), t.txnTime(), t.accountId(), null, null, null);
            return decide(t, debits, "REVERSAL", true, "REVERSAL_WITHOUT_DEBIT");
        }
        if (t.direction() == Direction.DR) {
            List<KindTxn> credits = kinds.candidates(t, t.amountPaise(), null, t.txnTime(),
                    t.txnTime().plus(KindRules.REVERSAL_WINDOW), t.accountId(), null, null, null).stream()
                    .filter(c -> KindRules.saysReversal(kinds.text(c.id()))).toList();
            if (credits.size() == 1) {
                pair(t, credits.getFirst(), "REVERSAL", true);
                return true;
            }
        }
        return false;
    }

    // ---- R-032-1 card bill payment ---------------------------------------------------------------------

    private boolean ccPayment(KindTxn t, String text) {
        boolean savingsDebit = t.direction() == Direction.DR && t.accountType() == AccountType.SAVINGS;
        boolean cardCredit = t.direction() == Direction.CR && t.accountType() == AccountType.CREDIT_CARD;
        if (!savingsDebit && !cardCredit) {
            return false;
        }
        AccountType partnerType = savingsDebit ? AccountType.CREDIT_CARD : AccountType.SAVINGS;
        List<KindTxn> partners = kinds.candidates(t, t.amountPaise(), null,
                        t.txnTime().minus(KindRules.CC_PAYMENT_WINDOW), t.txnTime().plus(KindRules.CC_PAYMENT_WINDOW),
                        null, t.accountId(), partnerType, null).stream()
                .filter(p -> {
                    UUID card = savingsDebit ? p.accountId() : t.accountId();
                    return KindRules.mentionsCard(text + "\n" + kinds.text(p.id()), kinds.numbers(card));
                })
                .toList();
        if (partners.isEmpty()) {
            if (cardCredit) {
                // A payment into the card with no debit we know of: from an untracked account, or something else?
                ask(t, List.of(), "CARD_CREDIT_WITHOUT_DEBIT");
                return true;
            }
            return false;
        }
        return decide(t, partners, "CC_PAYMENT", false, null);
    }

    // ---- R-032-2 own transfer --------------------------------------------------------------------------

    private boolean transfer(KindTxn t, String text) {
        if (t.accountType() != AccountType.SAVINGS) {
            return false;
        }
        List<KindTxn> partners = kinds.candidates(t, t.amountPaise(), null,
                t.txnTime().minus(KindRules.TRANSFER_WINDOW), t.txnTime().plus(KindRules.TRANSFER_WINDOW),
                null, t.accountId(), AccountType.SAVINGS, null);
        if (partners.isEmpty()) {
            return false;
        }
        if (partners.size() == 1) {
            KindTxn p = partners.getFirst();
            String partnerText = kinds.text(p.id());
            boolean hint = KindRules.mentionsOtherAccount(text, p.bank(), kinds.numbers(p.accountId()))
                    || KindRules.mentionsOtherAccount(partnerText, t.bank(), kinds.numbers(t.accountId()));
            if (hint) {
                pair(t, p, "TRANSFER", false);
            } else {
                ask(t, List.of(p.id()), "POSSIBLE_TRANSFER"); // never hide spend on a coincidence
            }
            return true;
        }
        ask(t, ids(partners), "MULTIPLE_TRANSFER_PARTNERS");
        return true;
    }

    // ---- R-032-4 refund --------------------------------------------------------------------------------

    private boolean refund(KindTxn t, String text) {
        if (t.direction() != Direction.CR || !KindRules.saysRefund(text)) {
            return false;
        }
        if (t.merchantId() == null) {
            ask(t, List.of(), "REFUND_WITHOUT_MERCHANT");
            return true;
        }
        List<KindTxn> debits = kinds.candidates(t, null, t.amountPaise(),
                t.txnTime().minus(KindRules.REFUND_WINDOW), t.txnTime(), null, null, null, t.merchantId());
        if (debits.isEmpty()) {
            ask(t, List.of(), "REFUND_WITHOUT_DEBIT");
            return true;
        }
        linkRefund(t, debits.getFirst()); // the most recent such debit (R-032-4)
        return true;
    }

    /** A new debit settles refund questions that were waiting for it (refund arrived first). */
    private void refundsWaitingForThisDebit(KindTxn debit) {
        if (debit.merchantId() == null) {
            return;
        }
        for (KindTxn credit : kinds.candidates(debit, null, null, debit.txnTime(),
                debit.txnTime().plus(KindRules.REFUND_WINDOW), null, null, null, debit.merchantId())) {
            if (credit.amountPaise() <= debit.amountPaise() && KindRules.saysRefund(kinds.text(credit.id()))) {
                linkRefund(credit, debit);
            }
        }
    }

    private void linkRefund(KindTxn credit, KindTxn debit) {
        kinds.setKind(credit.id(), "REFUND", debit.id(), "AUTO");
        closeQuestion(credit.id());
        events.publishEvent(new TransactionUpdated(credit.id()));
        log.info("event=kind_detected kind=REFUND transactionId={}", credit.id());
    }

    // ---- shared ----------------------------------------------------------------------------------------

    /** Exactly one partner → pair; several → ask; none → ask with {@code reasonIfNone} (or do nothing if null). */
    private boolean decide(KindTxn t, List<KindTxn> partners, String kind, boolean hide, String reasonIfNone) {
        if (partners.size() == 1) {
            pair(t, partners.getFirst(), kind, hide);
            return true;
        }
        if (partners.size() > 1) {
            ask(t, ids(partners), "MULTIPLE_" + kind + "_PARTNERS");
            return true;
        }
        if (reasonIfNone != null) {
            ask(t, List.of(), reasonIfNone);
            return true;
        }
        return false;
    }

    private void pair(KindTxn a, KindTxn b, String kind, boolean hide) {
        kinds.pair(a.id(), b.id(), kind, hide, "AUTO");
        closeQuestion(a.id());
        closeQuestion(b.id());
        events.publishEvent(new TransactionUpdated(a.id()));
        events.publishEvent(new TransactionUpdated(b.id()));
        log.info("event=kind_detected kind={} transactions={},{}", kind, a.id(), b.id());
    }

    /** R-032-5: no automatic change; one stable question per transaction (anchor raw message). */
    private void ask(KindTxn t, List<UUID> candidates, String reason) {
        String anchor = store.anchorRawMessageId(t.id()).orElse(null);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("transactionId", t.id().toString());
        payload.put("candidates", candidates.stream().map(UUID::toString).toList());
        payload.put("reason", reason);
        review.open(new OpenReview(ReviewType.UNKNOWN_KIND, key(anchor, t.id()), payload, anchor, t.id()));
    }

    private void closeQuestion(UUID txnId) {
        store.anchorRawMessageId(txnId).ifPresent(anchor -> review.autoClose(key(anchor, txnId)));
    }

    static String key(String anchorRawMessageId, UUID txnId) {
        return "UNKNOWN_KIND:" + (anchorRawMessageId != null ? anchorRawMessageId : txnId);
    }

    private static Direction opposite(Direction d) {
        return d == Direction.DR ? Direction.CR : Direction.DR;
    }

    private static List<UUID> ids(List<KindTxn> txns) {
        return txns.stream().map(KindTxn::id).toList();
    }
}
