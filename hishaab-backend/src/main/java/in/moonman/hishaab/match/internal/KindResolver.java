package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.match.TransactionUpdated;
import in.moonman.hishaab.match.internal.KindStore.KindTxn;
import in.moonman.hishaab.review.ReviewResolver;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.Direction;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Answers {@code UNKNOWN_KIND} (SPEC-032/033): {@code {kind, linkTo?}}. Pair kinds (TRANSFER, CC_PAYMENT,
 * REVERSAL) need {@code linkTo}: a visible transaction of the opposite direction and the same amount; both sides get
 * the kind (reversals are hidden). Your answer is {@code kind_source = USER}, so the rules never change it
 * (R-032-6). INVESTMENT is not offered here (SPEC-046).
 */
@Component
class KindResolver implements ReviewResolver {

    private static final Set<String> SINGLE = Set.of("SPEND", "INCOME", "REFUND");
    private static final Set<String> PAIR = Set.of("TRANSFER", "CC_PAYMENT", "REVERSAL");

    private final KindStore kinds;
    private final TransactionStore store;
    private final ApplicationEventPublisher events;
    private final ReviewService review;

    KindResolver(KindStore kinds, TransactionStore store, ApplicationEventPublisher events, ReviewService review) {
        this.kinds = kinds;
        this.store = store;
        this.events = events;
        this.review = review;
    }

    @Override
    public ReviewType type() {
        return ReviewType.UNKNOWN_KIND;
    }

    @Override
    public void validate(ReviewItemView item, Map<String, Object> resolution) {
        Object kindValue = resolution.get("kind");
        if (!(kindValue instanceof String kind) || !(SINGLE.contains(kind) || PAIR.contains(kind))) {
            throw Answers.invalid("'kind' must be one of " + SINGLE + " or " + PAIR);
        }
        KindTxn t = transaction(item);
        if (("SPEND".equals(kind) && t.direction() != Direction.DR)
                || (("INCOME".equals(kind) || "REFUND".equals(kind)) && t.direction() != Direction.CR)) {
            throw Answers.invalid(kind + " does not fit a " + t.direction() + " transaction");
        }
        UUID linkTo = Answers.optionalUuid(resolution, "linkTo");
        if (PAIR.contains(kind) && linkTo == null) {
            throw Answers.invalid(kind + " needs 'linkTo': the other side of the pair");
        }
        if (linkTo != null) {
            KindTxn other = kinds.get(linkTo).orElseThrow(() -> Answers.invalid("transaction " + linkTo + " not found"));
            boolean oppositeDirection = other.direction() != t.direction();
            boolean amountFits = "REFUND".equals(kind) ? other.amountPaise() >= t.amountPaise()
                    : other.amountPaise() == t.amountPaise();
            if (linkTo.equals(t.id()) || !oppositeDirection || !amountFits || "HIDDEN".equals(other.status())
                    || "INVESTMENT".equals(other.kind())) {
                throw Answers.invalid("'linkTo' must be a visible transaction in the other direction with a "
                        + ("REFUND".equals(kind) ? "larger or equal" : "matching") + " amount");
            }
        }
    }

    @Override
    public Map<String, Object> overrideValue(ReviewItemView item, Map<String, Object> resolution) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("kind", resolution.get("kind"));
        UUID linkTo = Answers.optionalUuid(resolution, "linkTo");
        if (linkTo != null) {
            value.put("linkToAnchorRawMessageId", store.anchorRawMessageId(linkTo).orElse(null));
        }
        return value;
    }

    /** R-034-7: "link to <anchor>" → the transaction now holding that anchor's evidence. */
    @Override
    public java.util.Optional<Map<String, Object>> resolutionFromOverride(ReviewItemView item, Map<String, Object> stored) {
        String kind = String.valueOf(stored.get("kind"));
        Object anchor = stored.get("linkToAnchorRawMessageId");
        if (anchor == null) {
            return java.util.Optional.of(Map.of("kind", kind));
        }
        return store.transactionWithEvidenceFrom(anchor.toString())
                .map(linkTo -> Map.of("kind", kind, "linkTo", linkTo.toString()));
    }

    @Override
    public void apply(ReviewItemView item, Map<String, Object> resolution) {
        KindTxn t = transaction(item);
        String kind = (String) resolution.get("kind");
        UUID linkTo = Answers.optionalUuid(resolution, "linkTo");
        if (PAIR.contains(kind)) {
            kinds.pair(t.id(), linkTo, kind, "REVERSAL".equals(kind), "USER");
            store.anchorRawMessageId(linkTo).ifPresent(a -> review.autoClose(KindDetector.key(a, linkTo)));
            events.publishEvent(new TransactionUpdated(linkTo));
        } else {
            kinds.setKind(t.id(), kind, linkTo, "USER");
        }
        events.publishEvent(new TransactionUpdated(t.id()));
    }

    private KindTxn transaction(ReviewItemView item) {
        UUID id = Answers.uuid(item.payload(), "transactionId");
        return kinds.get(id).orElseThrow(() ->
                new ApiException(HttpStatus.CONFLICT, "REVIEW_STALE", "the transaction in question no longer exists"));
    }
}
