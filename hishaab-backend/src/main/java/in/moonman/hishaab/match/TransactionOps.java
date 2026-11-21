package in.moonman.hishaab.match;

import in.moonman.hishaab.shared.Direction;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What other modules may read and change on a transaction (SPEC-046 needs this to keep investments out of spend).
 * Callers own the transaction boundary.
 */
public interface TransactionOps {

    /**
     * @param anchorRawMessageId the earliest evidence message: the transaction's identity across rebuilds (R-034-1)
     * @param counterparty       merchant name, or null
     */
    record TxnInfo(UUID id, long amountPaise, Direction direction, Instant txnTime, UUID accountId, String kind,
                   String kindSource, String status, String anchorRawMessageId, String counterparty) {
    }

    Optional<TxnInfo> find(UUID transactionId);

    /** The transaction holding this anchor message's evidence today. */
    Optional<UUID> transactionForAnchor(String anchorRawMessageId);

    /** Bodies of the transaction's evidence messages, original case, oldest first. Never log (H-6). */
    String text(UUID transactionId);

    /** Transactions with evidence from this message (for cleanup before reprocessing). */
    List<UUID> transactionsWithEvidenceFrom(String rawMessageId);

    /** {@code kind=INVESTMENT} (automatic), unless you set its kind yourself; settles an open kind question. */
    void markInvestment(UUID transactionId);

    /** Back to the default kind after an automatic INVESTMENT was withdrawn (only if still automatic). */
    void unmarkInvestment(UUID transactionId);

    /** Your answer "not an investment": {@code kind=SPEND}, set by you. */
    void markSpendByUser(UUID transactionId);

    /** Held out of totals until a question about it is answered. */
    void setPending(UUID transactionId);

    /** R-033-3: a PENDING transaction with no other open question becomes CONFIRMED. */
    void confirmIfSettled(UUID transactionId, UUID resolvingItemId);
}
