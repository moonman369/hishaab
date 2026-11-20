package in.moonman.hishaab.review;

import in.moonman.hishaab.review.ReviewService.ReviewStatus;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import java.util.UUID;

/** R-033-5: review events, published inside the transaction that caused them. */
public final class ReviewEvents {

    private ReviewEvents() {
    }

    public record ReviewOpened(UUID reviewItemId, ReviewType type) {
    }

    /** Any status change away from or back to OPEN (resolved, dismissed, auto-closed, reopened). */
    public record ReviewStatusChanged(UUID reviewItemId, ReviewType type, ReviewStatus status) {
    }
}
