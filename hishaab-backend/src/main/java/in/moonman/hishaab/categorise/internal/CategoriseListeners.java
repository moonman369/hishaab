package in.moonman.hishaab.categorise.internal;

import in.moonman.hishaab.match.MerchantMerged;
import in.moonman.hishaab.match.TransactionCreated;
import in.moonman.hishaab.match.TransactionUpdated;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Synchronous, inside the publisher's transaction (processing, merge, replay). */
@Component
class CategoriseListeners {

    private final JdbcCategoryService categories;

    CategoriseListeners(JdbcCategoryService categories) {
        this.categories = categories;
    }

    @EventListener
    void on(TransactionCreated event) {
        categories.categorise(event.transactionId());
    }

    /** New evidence may add a merchant or counterparty text a rule matches. */
    @EventListener
    void on(TransactionUpdated event) {
        categories.categorise(event.transactionId());
    }

    @EventListener
    void on(MerchantMerged event) {
        categories.repointRules(event.fromMerchantId(), event.intoMerchantId());
    }
}
