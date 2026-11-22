package in.moonman.hishaab.review;

import java.util.UUID;

/**
 * SPI for {@code ORPHAN_OVERRIDE} answer {@code REAPPLY} (R-034-8): put an orphaned edit on another transaction
 * and apply it now. Implemented by the module that owns the edits ({@code match}); called inside the resolve
 * transaction.
 */
public interface OverrideReapplier {

    /**
     * @throws in.moonman.hishaab.shared.ApiException 400 {@code INVALID_RESOLUTION} if the edit cannot go on that
     *                                                transaction (it is rolled back with the answer)
     */
    void reapply(UUID overrideId, UUID transactionId);
}
