package in.moonman.hishaab.review;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Public API of the review module. SPEC-015 needs only "open a question" and "clear the open questions for a
 * message"; SPEC-033 adds listing, resolving and dismissing.
 */
public interface ReviewService {

    /**
     * Opens a review item unless one with the same {@code dedupKey} already exists (R-033-4).
     *
     * @return true if a new item was opened
     */
    boolean open(OpenReview request);

    /** Deletes still-{@code OPEN} items about this raw message (derived data, R-015-7). Answered items are kept. */
    int deleteOpenForRawMessage(String rawMessageId);

    /** Deletes every still-{@code OPEN} item tied to a raw message (used by reprocess-all). */
    int deleteOpenForAllRawMessages();

    /** Deletes still-{@code OPEN} items about this transaction (it is being removed as derived data). */
    int deleteOpenForTransaction(UUID transactionId);

    /** Same, but keeps {@code keepItemId} (the item being answered right now). */
    int deleteOpenForTransaction(UUID transactionId, UUID keepItemId);

    /** Open items about this transaction, not counting {@code exceptItemId} (R-033-3). */
    long openCountForTransaction(UUID transactionId, UUID exceptItemId);

    /** Deletes every still-{@code OPEN} item tied to a transaction (used by reprocess-all). */
    int deleteOpenForAllTransactions();

    /** Marks an open item {@code AUTO_CLOSED} because later data settled it. @return true if it was open */
    boolean autoClose(String dedupKey);

    /**
     * A question that was answered or dismissed before {@code closedBefore} and is still true is asked again with a
     * fresh payload (e.g. R-035-7: an account still stale another {@code staleDays} after you acknowledged it).
     * An item that data auto-closed is reopened whenever the condition is true again.
     *
     * @return true if it was reopened
     */
    boolean reopenIfClosedBefore(String dedupKey, java.time.Instant closedBefore, Map<String, Object> payload);

    /** Open items of one type, oldest first. */
    List<OpenItem> findOpen(ReviewType type);

    // ---- SPEC-033: the queue -------------------------------------------------------------------------------

    /** Newest first. {@code status}/{@code type} null = any. */
    List<ReviewItemView> list(ReviewStatus status, ReviewType type, int limit);

    ReviewItemView get(UUID id);

    /** Cheap count for badges (R-033-5). */
    long openCount();

    long openCount(ReviewType type);

    /**
     * After a full rebuild (SPEC-034): active review answers that were not replayed since {@code rebuildStartedAt}
     * found no question to answer → one {@code ORPHAN_OVERRIDE} each. Answers whose stored value has
     * {@code permanent: true} are skipped: they created lasting data (e.g. an investment, SPEC-046), so the question
     * not coming back is the expected result. @return how many were flagged
     */
    int flagUnreplayedAnswers(java.time.Instant rebuildStartedAt);

    /** Opens (once) an {@code ORPHAN_OVERRIDE} question about an override that has nothing left to apply to. */
    boolean openOrphan(UUID overrideId, String anchorRawMessageId, String field, String detail, String reason);

    /**
     * R-033-1/2: validates the answer with the type's {@link ReviewResolver}, applies it, writes the override and
     * marks the item {@code RESOLVED}, all in one transaction. 400 {@code INVALID_RESOLUTION} (item stays OPEN),
     * 400 {@code RESOLUTION_NOT_SUPPORTED} (type has no resolver yet), 409 {@code REVIEW_NOT_OPEN}.
     */
    ReviewItemView resolve(UUID id, Map<String, Object> resolution);

    /** You choose not to answer. 409 {@code REVIEW_NOT_OPEN} unless OPEN. */
    ReviewItemView dismiss(UUID id);

    /**
     * Dismissed → OPEN. Resolved → OPEN only if the resolver can undo its answer (409 {@code UNDO_NOT_SUPPORTED}
     * otherwise); the answer's override is revoked.
     */
    ReviewItemView reopen(UUID id);

    record ReviewItemView(UUID id, ReviewType type, ReviewStatus status, Map<String, Object> payload,
                          Map<String, Object> resolution, String rawMessageId, UUID transactionId,
                          java.time.Instant createdAt, java.time.Instant resolvedAt) {
    }

    enum ReviewType {
        AMBIGUOUS_MATCH, UNPARSED, LOW_CONFIDENCE, UNKNOWN_CATEGORY, UNKNOWN_KIND, BALANCE_GAP, ORPHAN_OVERRIDE,
        INSTALMENT_AMBIGUOUS, SIP_SCHEDULE_SUGGESTION, EMAIL_ONLY, BALANCE_STALE
    }

    record OpenItem(UUID id, ReviewType type, String dedupKey, Map<String, Object> payload, String rawMessageId,
                    UUID transactionId) {
    }

    enum ReviewStatus { OPEN, RESOLVED, DISMISSED, AUTO_CLOSED }

    /** @param payload JSON-serialisable payload (SPEC-033 payload shapes) */
    record OpenReview(ReviewType type, String dedupKey, Map<String, Object> payload, String rawMessageId,
                      UUID transactionId) {

        public OpenReview {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(dedupKey, "dedupKey");
            Objects.requireNonNull(payload, "payload");
        }

        /** R-015-6: a message that looks like money but could not be parsed. */
        public static OpenReview unparsed(String rawMessageId, String reason) {
            return new OpenReview(ReviewType.UNPARSED, ReviewType.UNPARSED + ":" + rawMessageId,
                    Map.of("rawMessageId", rawMessageId, "reason", reason), rawMessageId, null);
        }
    }
}
