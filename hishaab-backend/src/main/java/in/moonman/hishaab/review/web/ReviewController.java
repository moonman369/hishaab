package in.moonman.hishaab.review.web;

import io.swagger.v3.oas.annotations.Operation;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewStatus;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** SPEC-033 API (user auth). */
@RestController
@Validated
@RequestMapping("/api/v1/review")
class ReviewController {

    private final ReviewService review;

    ReviewController(ReviewService review) {
        this.review = review;
    }

    /** Newest first. Default {@code status=OPEN}; {@code status=ALL} for every status. */
    @Operation(operationId = "listReviewItems")
    @GetMapping
    List<ReviewItemView> list(@RequestParam(defaultValue = "OPEN") String status,
                              @RequestParam(required = false) ReviewType type,
                              @RequestParam(defaultValue = "100") @Min(1) @Max(500) int limit) {
        ReviewStatus s = "ALL".equalsIgnoreCase(status) ? null : ReviewStatus.valueOf(status.toUpperCase());
        return review.list(s, type, limit);
    }

    @Operation(operationId = "countOpenReviewItems")
    @GetMapping("/count")
    Map<String, Long> count() {
        return Map.of("open", review.openCount());
    }

    @Operation(operationId = "getReviewItem")
    @GetMapping("/{id}")
    ReviewItemView get(@PathVariable UUID id) {
        return review.get(id);
    }

    @Operation(operationId = "resolveReviewItem")
    @PostMapping("/{id}/resolve")
    ReviewItemView resolve(@PathVariable UUID id, @Valid @RequestBody ResolveRequest request) {
        return review.resolve(id, request.resolution());
    }

    @Operation(operationId = "dismissReviewItem")
    @PostMapping("/{id}/dismiss")
    ReviewItemView dismiss(@PathVariable UUID id) {
        return review.dismiss(id);
    }

    @Operation(operationId = "reopenReviewItem")
    @PostMapping("/{id}/reopen")
    ReviewItemView reopen(@PathVariable UUID id) {
        return review.reopen(id);
    }

    record ResolveRequest(@NotNull Map<String, Object> resolution) {
    }
}
