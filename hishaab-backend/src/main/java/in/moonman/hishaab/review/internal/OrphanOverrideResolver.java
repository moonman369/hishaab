package in.moonman.hishaab.review.internal;

import in.moonman.hishaab.review.OverrideReapplier;
import in.moonman.hishaab.review.ReviewResolver;
import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.shared.ApiException;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Answers {@code ORPHAN_OVERRIDE} (R-034-4): {@code {action:"DROP"}} revokes the override that no longer applies.
 * {@code REAPPLY {transactionId}} re-attaches an edit to that transaction (SPEC-042, via {@link OverrideReapplier}). Orphan answers
 * are not themselves stored as overrides; otherwise every DROP would leave a new orphan behind.
 */
@Component
class OrphanOverrideResolver implements ReviewResolver {

    private final JdbcTemplate jdbc;
    private final ObjectProvider<OverrideReapplier> reapplier;

    OrphanOverrideResolver(JdbcTemplate jdbc, ObjectProvider<OverrideReapplier> reapplier) {
        this.jdbc = jdbc;
        this.reapplier = reapplier;
    }

    @Override
    public ReviewType type() {
        return ReviewType.ORPHAN_OVERRIDE;
    }

    @Override
    public boolean storesOverride() {
        return false;
    }

    @Override
    public void validate(ReviewItemView item, Map<String, Object> resolution) {
        Object action = resolution.get("action");
        if (!"DROP".equals(action) && !"REAPPLY".equals(action)) {
            throw invalid("'action' must be DROP or REAPPLY");
        }
        overrideId(item);
        if ("REAPPLY".equals(action)) {
            transactionId(resolution);
        }
    }

    @Override
    public void apply(ReviewItemView item, Map<String, Object> resolution) {
        if ("REAPPLY".equals(resolution.get("action"))) {
            reapplier.getObject().reapply(overrideId(item), transactionId(resolution)); // revokes the old one
            return;
        }
        jdbc.update("UPDATE user_override SET revoked_at = now() WHERE id = ? AND revoked_at IS NULL", overrideId(item));
    }

    private static UUID transactionId(Map<String, Object> resolution) {
        try {
            return UUID.fromString(String.valueOf(resolution.get("transactionId")));
        } catch (IllegalArgumentException e) {
            throw invalid("REAPPLY needs 'transactionId'");
        }
    }

    private static UUID overrideId(ReviewItemView item) {
        try {
            return UUID.fromString(String.valueOf(item.payload().get("overrideId")));
        } catch (IllegalArgumentException e) {
            throw invalid("this question has no valid override id");
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RESOLUTION", detail);
    }
}
