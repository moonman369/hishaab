package in.moonman.hishaab.review;

import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import java.util.Map;

/**
 * Answers one review type (SPEC-033). Implemented by the module that owns the data the answer changes
 * (e.g. {@code match} for AMBIGUOUS_MATCH / EMAIL_ONLY, {@code ingest} for UNPARSED) and called by the review
 * module inside the resolve transaction.
 */
public interface ReviewResolver {

    ReviewType type();

    /**
     * R-033-2: checks the answer against the type's allowed shapes and the item's payload.
     *
     * @throws in.moonman.hishaab.shared.ApiException 400 {@code INVALID_RESOLUTION}
     */
    void validate(ReviewItemView item, Map<String, Object> resolution);

    /**
     * Applies the answer. Runs in the same transaction as the item's status change; throwing rolls everything back.
     */
    void apply(ReviewItemView item, Map<String, Object> resolution);

    /**
     * What to store in the {@code REVIEW_ANSWER} user override (R-033-1), which the review module writes after
     * {@link #apply}. Must survive a rebuild: refer to transactions by their anchor raw-message id, never by
     * transaction UUID (UUIDs change when transactions are rebuilt). Default: the resolution as given.
     */
    default Map<String, Object> overrideValue(ReviewItemView item, Map<String, Object> resolution) {
        return resolution;
    }

    /**
     * R-034-7: turns a stored override value back into an answer for the re-raised question (fresh payload in
     * {@code item}), translating anchor raw-message ids into today's transaction ids. Empty → the answer no longer
     * fits → {@code ORPHAN_OVERRIDE}. Default: the stored value is already a valid answer.
     */
    default java.util.Optional<Map<String, Object>> resolutionFromOverride(ReviewItemView item,
                                                                          Map<String, Object> storedValue) {
        return java.util.Optional.of(storedValue);
    }

    /** Whether answers of this type are stored as overrides (false for meta-questions such as orphans). */
    default boolean storesOverride() {
        return true;
    }

    /** Whether {@link #undo} can reverse this answer (for reopen). */
    default boolean canUndo(ReviewItemView item) {
        return false;
    }

    /** Reverses an answer previously applied by {@link #apply}. Only called when {@link #canUndo} is true. */
    default void undo(ReviewItemView item) {
        throw new UnsupportedOperationException("undo");
    }
}
