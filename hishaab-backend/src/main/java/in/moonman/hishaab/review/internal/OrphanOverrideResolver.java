package in.moonman.hishaab.review.internal;

import in.moonman.hishaab.review.ReviewResolver;
import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.shared.ApiException;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Answers {@code ORPHAN_OVERRIDE} (R-034-4): {@code {action:"DROP"}} revokes the override that no longer applies.
 * {@code REAPPLY} (re-attach an edit to another transaction) arrives with the edit API (SPEC-042). Orphan answers
 * are not themselves stored as overrides; otherwise every DROP would leave a new orphan behind.
 */
@Component
class OrphanOverrideResolver implements ReviewResolver {

    private final JdbcTemplate jdbc;

    OrphanOverrideResolver(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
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
        if ("REAPPLY".equals(action)) {
            throw invalid("REAPPLY is not available yet (it comes with transaction editing); use DROP");
        }
        if (!"DROP".equals(action)) {
            throw invalid("'action' must be DROP");
        }
        overrideId(item);
    }

    @Override
    public void apply(ReviewItemView item, Map<String, Object> resolution) {
        jdbc.update("UPDATE user_override SET revoked_at = now() WHERE id = ? AND revoked_at IS NULL", overrideId(item));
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
