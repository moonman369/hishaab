package in.moonman.hishaab.match;

import java.util.List;
import java.util.UUID;

/**
 * SPEC-042: your direct fixes to transactions. Every change writes a {@code user_override} (so it survives
 * rebuilds) and {@code audit_log} (R-042-1). Categories are set through {@code categorise.CategoryService}.
 * Split parts have no message of their own: edit the split of their parent instead (409 {@code SPLIT_PART}).
 */
public interface TransactionEditor {

    /** One part of a split. {@code categoryId} may be null (uncategorised). */
    record SplitPart(long amountPaise, UUID categoryId, String note) {
    }

    /** {@code kind} one of SPEND, INCOME, TRANSFER, REFUND, CC_PAYMENT, REVERSAL, INVESTMENT (set by you). */
    void setKind(UUID transactionId, String kind);

    /** Blank or null clears the note. */
    void setNote(UUID transactionId, String note);

    /** Hidden transactions never count (H-10); un-hiding makes it CONFIRMED. */
    void setHidden(UUID transactionId, boolean hidden);

    /**
     * R-042-3: parts must sum exactly to the amount (400 {@code SPLIT_SUM_MISMATCH}); at least 2 parts. The
     * parent becomes HIDDEN; a new split replaces an earlier one. @return the parts' transaction ids
     */
    List<UUID> split(UUID transactionId, List<SplitPart> parts);

    /**
     * R-042-4: same direction and amount, else 409 {@code MERGE_MISMATCH}. The one whose first message is older
     * survives and gets the other's evidence. @return the surviving transaction
     */
    UUID merge(UUID a, UUID b);

    /**
     * Moves the given evidence (some, not all) out into a new transaction; a rebuild keeps them apart.
     *
     * @return the new transaction
     */
    UUID unmerge(UUID transactionId, List<UUID> evidenceIds);

    /** 404 {@code TRANSACTION_NOT_FOUND}; 409 {@code SPLIT_PART} for a split part. */
    void requireEditable(UUID transactionId);

    /** The transaction's merchant, if it has one (for "always" category rules). */
    java.util.Optional<UUID> merchantOf(UUID transactionId);
}
