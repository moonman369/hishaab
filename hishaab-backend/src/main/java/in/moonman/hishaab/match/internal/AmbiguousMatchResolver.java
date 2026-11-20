package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.review.ReviewResolver;
import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.shared.ApiException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Answers {@code AMBIGUOUS_MATCH} (SPEC-033): {@code {action:"MERGE", into:<candidate id>}} or
 * {@code {action:"KEEP_SEPARATE"}}. Two shapes of question:
 * <ul>
 *   <li>about a PENDING transaction ({@code payload.transactionId}) — MERGE folds it into the candidate;
 *       KEEP_SEPARATE confirms it;</li>
 *   <li>about an unlinked record ({@code payload.parsedRecordId}, e.g. an email with two candidates) — MERGE
 *       attaches it to the candidate; KEEP_SEPARATE makes it its own CONFIRMED transaction.</li>
 * </ul>
 */
@Component
class AmbiguousMatchResolver implements ReviewResolver {

    private final Matcher matcher;

    AmbiguousMatchResolver(Matcher matcher) {
        this.matcher = matcher;
    }

    @Override
    public ReviewType type() {
        return ReviewType.AMBIGUOUS_MATCH;
    }

    @Override
    public void validate(ReviewItemView item, Map<String, Object> resolution) {
        String action = Answers.action(resolution, "MERGE", "KEEP_SEPARATE");
        if ("MERGE".equals(action)) {
            UUID into = Answers.uuid(resolution, "into");
            List<String> candidates = Answers.stringList(item.payload(), "candidateIds");
            if (!candidates.contains(into.toString())) {
                throw Answers.invalid("'into' must be one of the candidates " + candidates);
            }
            if (matcher.transaction(into).isEmpty() || matcher.isHidden(into)) {
                throw Answers.invalid("candidate " + into + " no longer exists");
            }
        }
        UUID recordId = Answers.optionalUuid(item.payload(), "parsedRecordId");
        if (recordId != null && matcher.isMatched(recordId)) {
            throw Answers.invalid("this message is already linked to a transaction");
        }
        UUID pending = Answers.optionalUuid(item.payload(), "transactionId");
        if (pending != null && matcher.transaction(pending).isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "REVIEW_STALE", "the transaction in question no longer exists");
        }
    }

    @Override
    public Map<String, Object> overrideValue(ReviewItemView item, Map<String, Object> resolution) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("action", resolution.get("action"));
        if ("MERGE".equals(resolution.get("action"))) {
            value.put("intoAnchorRawMessageId", matcher.anchorOf(Answers.uuid(resolution, "into")));
        }
        return value;
    }

    /** R-034-7: "merge into <anchor>" → the transaction now holding that anchor's evidence. */
    @Override
    public java.util.Optional<Map<String, Object>> resolutionFromOverride(ReviewItemView item, Map<String, Object> stored) {
        if (!"MERGE".equals(stored.get("action"))) {
            return java.util.Optional.of(Map.of("action", String.valueOf(stored.get("action"))));
        }
        return matcher.transactionForAnchor((String) stored.get("intoAnchorRawMessageId"))
                .map(into -> Map.of("action", "MERGE", "into", into.toString()));
    }

    @Override
    public void apply(ReviewItemView item, Map<String, Object> resolution) {
        boolean merge = "MERGE".equals(resolution.get("action"));
        UUID pending = Answers.optionalUuid(item.payload(), "transactionId");
        if (pending != null) {
            if (merge) {
                matcher.merge(pending, Answers.uuid(resolution, "into"), item.id());
            } else {
                matcher.confirmIfSettled(pending, item.id()); // KEEP_SEPARATE (R-033-3, AC-033-3)
            }
            return;
        }
        UUID recordId = Answers.uuid(item.payload(), "parsedRecordId");
        if (merge) {
            matcher.attachManually(recordId, Answers.uuid(resolution, "into"));
        } else {
            matcher.createConfirmedFrom(recordId);
        }
    }
}
