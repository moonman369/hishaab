package in.moonman.hishaab.invest.internal;

import in.moonman.hishaab.invest.internal.InstalmentMatching.Source;
import in.moonman.hishaab.match.TransactionOps;
import in.moonman.hishaab.review.ReviewResolver;
import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.shared.ApiException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Answers {@code INSTALMENT_AMBIGUOUS} (R-046-6): {@code {action:"PICK", instalmentId:<candidate>}} or
 * {@code {action:"NONE"}} (it proves none of them; a bank debit stays ordinary spend). Stored by
 * investment + due date, which survive rebuilds.
 */
@Component
class InstalmentAmbiguousResolver implements ReviewResolver {

    private final InstalmentMatching matching;
    private final TransactionOps txns;

    InstalmentAmbiguousResolver(InstalmentMatching matching, TransactionOps txns) {
        this.matching = matching;
        this.txns = txns;
    }

    @Override
    public ReviewType type() {
        return ReviewType.INSTALMENT_AMBIGUOUS;
    }

    @Override
    public void validate(ReviewItemView item, Map<String, Object> resolution) {
        String action = InvestAnswers.action(resolution, "PICK", "NONE");
        source(item);
        if ("PICK".equals(action)) {
            UUID chosen = InvestAnswers.uuid(resolution, "instalmentId");
            if (candidate(item, chosen).isEmpty()) {
                throw InvestAnswers.invalid("'instalmentId' must be one of the candidates");
            }
        }
    }

    @Override
    public void apply(ReviewItemView item, Map<String, Object> resolution) {
        Source s = source(item);
        if ("PICK".equals(resolution.get("action"))) {
            matching.attach(s, InvestAnswers.uuid(resolution, "instalmentId"), item.id());
        } else if (s.transactionId() != null) {
            txns.confirmIfSettled(s.transactionId(), item.id());
        }
    }

    @Override
    public Map<String, Object> overrideValue(ReviewItemView item, Map<String, Object> resolution) {
        if (!"PICK".equals(resolution.get("action"))) {
            return Map.of("action", "NONE");
        }
        Map<String, Object> c = candidate(item, InvestAnswers.uuid(resolution, "instalmentId")).orElseThrow();
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("action", "PICK");
        value.put("investmentId", c.get("investmentId"));
        value.put("dueDate", c.get("dueDate"));
        return value;
    }

    /** R-034-7: "investment X, due D" → that instalment, if it is still a candidate. */
    @Override
    public Optional<Map<String, Object>> resolutionFromOverride(ReviewItemView item, Map<String, Object> stored) {
        if (!"PICK".equals(stored.get("action"))) {
            return Optional.of(Map.of("action", "NONE"));
        }
        return candidates(item).stream()
                .filter(c -> String.valueOf(c.get("investmentId")).equals(String.valueOf(stored.get("investmentId")))
                        && String.valueOf(c.get("dueDate")).equals(String.valueOf(stored.get("dueDate"))))
                .findFirst()
                .map(c -> Map.of("action", "PICK", "instalmentId", String.valueOf(c.get("instalmentId"))));
    }

    private Source source(ReviewItemView item) {
        return matching.fromPayload(item.payload()).orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                "REVIEW_STALE", "the message or transaction in question no longer applies"));
    }

    private static Optional<Map<String, Object>> candidate(ReviewItemView item, UUID instalmentId) {
        return candidates(item).stream()
                .filter(c -> instalmentId.toString().equals(String.valueOf(c.get("instalmentId")))).findFirst();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> candidates(ReviewItemView item) {
        Object v = item.payload().get("candidates");
        return v instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }
}
