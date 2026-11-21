package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.ingest.ReprocessingRequested;
import in.moonman.hishaab.match.AccountMerged;
import in.moonman.hishaab.match.MerchantMerged;
import in.moonman.hishaab.match.TransactionCreated;
import in.moonman.hishaab.parse.ParsedMessage.RecordType;
import in.moonman.hishaab.parse.RecordParsed;
import in.moonman.hishaab.review.ReviewService;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * All listeners are synchronous: they run inside the publisher's transaction, so a failure rolls the whole step
 * back (the message ends ERROR, or the merge/reprocess fails) instead of leaving half-done data.
 */
@Component
class MatchListeners {

    private static final Logger log = LoggerFactory.getLogger(MatchListeners.class);

    private final Matcher matcher;
    private final TransactionStore store;
    private final ReviewService review;
    private final KindDetector kindDetector;
    private final KindStore kinds;

    MatchListeners(Matcher matcher, TransactionStore store, ReviewService review, KindDetector kindDetector,
                   KindStore kinds) {
        this.matcher = matcher;
        this.store = store;
        this.review = review;
        this.kindDetector = kindDetector;
        this.kinds = kinds;
    }

    /** SPEC-032: special kinds, in the same transaction that created the transaction. */
    @EventListener
    @Order(100) // before SPEC-046's instalment matching (@Order(200))
    void on(TransactionCreated event) {
        kindDetector.detect(event.transactionId());
    }

    /** SPEC-015 → SPEC-031, inside the per-message transaction and under the processing lock. */
    @EventListener
    void on(RecordParsed event) {
        if (event.recordType() == RecordType.TRANSACTION) {
            matcher.match(event.parsedRecordId());
        }
    }

    /** R-031-11. */
    @EventListener
    void on(AccountMerged event) {
        int moved = store.repointAccount(event.fromAccountId(), event.intoAccountId());
        log.info("event=transactions_repointed kind=account moved={}", moved);
    }

    @EventListener
    void on(MerchantMerged event) {
        int moved = store.repointMerchant(event.fromMerchantId(), event.intoMerchantId());
        log.info("event=transactions_repointed kind=merchant moved={}", moved);
    }

    /** R-015-7: transactions and evidence are derived; clear them before the parsed records go. */
    @EventListener
    void on(ReprocessingRequested event) {
        if (event.all()) {
            review.deleteOpenForAllTransactions();
            store.deleteAll();
            return;
        }
        List<UUID> affected = store.transactionsWithEvidenceFrom(event.rawMessageId());
        store.deleteEvidenceFrom(event.rawMessageId());
        for (UUID txnId : affected) {
            if (!store.hasAnyEvidence(txnId)) {
                kinds.releasePartners(txnId); // the pair re-forms when the rebuilt transaction is created
                review.deleteOpenForTransaction(txnId);
                store.delete(txnId);
            }
        }
    }
}
