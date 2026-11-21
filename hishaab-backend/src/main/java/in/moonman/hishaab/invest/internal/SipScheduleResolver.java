package in.moonman.hishaab.invest.internal;

import in.moonman.hishaab.invest.InvestmentService.Frequency;
import in.moonman.hishaab.invest.InvestmentService.InvestmentInput;
import in.moonman.hishaab.invest.InvestmentService.InvestmentType;
import in.moonman.hishaab.invest.internal.InstalmentMatching.Source;
import in.moonman.hishaab.match.TransactionOps;
import in.moonman.hishaab.review.ReviewResolver;
import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.shared.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Answers {@code SIP_SCHEDULE_SUGGESTION} (R-046-7/8):
 * <ul>
 *   <li>{@code {action:"CREATE_SCHEDULE", name?, amountPaise?, scheduleDay?, matchText?}} — creates the suggested
 *       monthly SIP (your fields win) and matches this message to it;</li>
 *   <li>{@code {action:"LINK", investmentId}} — it is that investment's instalment in this message's window;</li>
 *   <li>{@code {action:"NOT_INVESTMENT"}} — a bank debit becomes ordinary spend, set by you.</li>
 * </ul>
 * A created schedule is stored as "link to investment X" marked {@code permanent}: after a rebuild the debit
 * matches the investment by itself, so the question not coming back is expected (no orphan).
 */
@Component
class SipScheduleResolver implements ReviewResolver {

    private final InstalmentMatching matching;
    private final JdbcInvestmentService investments;
    private final TransactionOps txns;

    SipScheduleResolver(InstalmentMatching matching, JdbcInvestmentService investments, TransactionOps txns) {
        this.matching = matching;
        this.investments = investments;
        this.txns = txns;
    }

    @Override
    public ReviewType type() {
        return ReviewType.SIP_SCHEDULE_SUGGESTION;
    }

    @Override
    public void validate(ReviewItemView item, Map<String, Object> resolution) {
        String action = InvestAnswers.action(resolution, "CREATE_SCHEDULE", "LINK", "NOT_INVESTMENT");
        Source s = source(item);
        switch (action) {
            case "CREATE_SCHEDULE" -> input(item, resolution); // shape checks; the service validates the rest
            case "LINK" -> {
                UUID investmentId = InvestAnswers.uuid(resolution, "investmentId");
                if (matching.instalmentInWindow(investmentId, s).isEmpty()) {
                    throw InvestAnswers.invalid("that investment has no instalment due near " + s.evidence().date());
                }
            }
            default -> { }
        }
    }

    @Override
    public void apply(ReviewItemView item, Map<String, Object> resolution) {
        Source s = source(item);
        switch (String.valueOf(resolution.get("action"))) {
            case "CREATE_SCHEDULE" -> {
                investments.create(createdId(item), input(item, resolution), true);
                matching.run(s, item.id());
            }
            case "LINK" -> matching.instalmentInWindow(InvestAnswers.uuid(resolution, "investmentId"), s)
                    .ifPresent(instalmentId -> matching.attach(s, instalmentId, item.id()));
            default -> {
                if (s.transactionId() != null) {
                    txns.markSpendByUser(s.transactionId());
                }
            }
        }
        if (s.transactionId() != null) {
            txns.confirmIfSettled(s.transactionId(), item.id());
        }
    }

    @Override
    public Map<String, Object> overrideValue(ReviewItemView item, Map<String, Object> resolution) {
        Map<String, Object> value = new LinkedHashMap<>();
        String action = String.valueOf(resolution.get("action"));
        value.put("action", action);
        if ("CREATE_SCHEDULE".equals(action)) {
            value.put("investmentId", createdId(item).toString());
            value.put("permanent", true);
        } else if ("LINK".equals(action)) {
            value.put("investmentId", String.valueOf(resolution.get("investmentId")));
        }
        return value;
    }

    /** R-034-7: a schedule you created → link to it (it exists now; never create it twice). */
    @Override
    public Optional<Map<String, Object>> resolutionFromOverride(ReviewItemView item, Map<String, Object> stored) {
        String action = String.valueOf(stored.get("action"));
        if ("CREATE_SCHEDULE".equals(action) || "LINK".equals(action)) {
            return Optional.of(Map.of("action", "LINK", "investmentId", String.valueOf(stored.get("investmentId"))));
        }
        return Optional.of(Map.of("action", action));
    }

    /** Derived from the item, so the stored answer can name the investment before it exists. */
    static UUID createdId(ReviewItemView item) {
        return UUID.nameUUIDFromBytes(("SIP_SCHEDULE:" + item.id()).getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static InvestmentInput input(ReviewItemView item, Map<String, Object> resolution) {
        Map<String, Object> suggestion = item.payload().get("suggestion") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        String name = string(resolution, "name", string(suggestion, "name", "SIP"));
        long amount = number(resolution, "amountPaise", number(suggestion, "amountPaise", 0L));
        int day = (int) number(resolution, "scheduleDay", number(suggestion, "scheduleDay", 1L));
        Object matchText = resolution.get("matchText");
        if (matchText != null && !(matchText instanceof List<?>)) {
            throw InvestAnswers.invalid("'matchText' must be a list of strings");
        }
        String account = string(suggestion, "accountId", null);
        LocalDate start = LocalDate.parse(String.valueOf(suggestion.get("startDate")));
        return new InvestmentInput(name, InvestmentType.SIP, amount, account == null ? null : UUID.fromString(account),
                Frequency.MONTHLY, null, day, start, null, null,
                matchText == null ? List.of() : ((List<Object>) matchText).stream().map(String::valueOf).toList(),
                null);
    }

    private static String string(Map<String, Object> map, String key, String fallback) {
        Object v = map.get(key);
        if (v == null) {
            return fallback;
        }
        if (!(v instanceof String s)) {
            throw InvestAnswers.invalid("'" + key + "' must be a string");
        }
        return s;
    }

    private static long number(Map<String, Object> map, String key, long fallback) {
        Object v = map.get(key);
        if (v == null) {
            return fallback;
        }
        if (!(v instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue())) {
            throw InvestAnswers.invalid("'" + key + "' must be a whole number");
        }
        return n.longValue();
    }

    private Source source(ReviewItemView item) {
        return matching.fromPayload(item.payload()).orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                "REVIEW_STALE", "the message or transaction in question no longer applies"));
    }
}
