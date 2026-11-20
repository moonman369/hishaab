package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.parse.ParsedRecords.StoredRecord;
import in.moonman.hishaab.review.ReviewResolver;
import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Answers {@code EMAIL_ONLY} (R-031-9): {@code ADD} → a CONFIRMED transaction with the email as its evidence;
 * {@code LINK} → attach to {@code transactionId}; {@code IGNORE} → nothing. Only your answer can make an email
 * count (HLD D-27).
 */
@Component
class EmailOnlyResolver implements ReviewResolver {

    private final Matcher matcher;

    EmailOnlyResolver(Matcher matcher) {
        this.matcher = matcher;
    }

    @Override
    public ReviewType type() {
        return ReviewType.EMAIL_ONLY;
    }

    @Override
    public void validate(ReviewItemView item, Map<String, Object> resolution) {
        String action = Answers.action(resolution, "ADD", "LINK", "IGNORE");
        UUID recordId = Answers.uuid(item.payload(), "parsedRecordId");
        if (!"IGNORE".equals(action) && matcher.isMatched(recordId)) {
            throw Answers.invalid("this email is already linked to a transaction");
        }
        if ("LINK".equals(action)) {
            UUID txnId = Answers.uuid(resolution, "transactionId");
            TransactionStore.Txn txn = matcher.transaction(txnId)
                    .orElseThrow(() -> Answers.invalid("transaction " + txnId + " not found"));
            StoredRecord email = matcher.record(recordId);
            if (matcher.isHidden(txnId) || txn.cand().direction() != email.fields().direction()) {
                throw Answers.invalid("an email can only be linked to a visible transaction of the same direction");
            }
        }
    }

    @Override
    public Map<String, Object> overrideValue(ReviewItemView item, Map<String, Object> resolution) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("action", resolution.get("action"));
        if ("LINK".equals(resolution.get("action"))) {
            value.put("transactionAnchorRawMessageId", matcher.anchorOf(Answers.uuid(resolution, "transactionId")));
        }
        return value;
    }

    /** R-034-7: "link to <anchor>" → the transaction now holding that anchor's evidence. */
    @Override
    public java.util.Optional<Map<String, Object>> resolutionFromOverride(ReviewItemView item, Map<String, Object> stored) {
        if (!"LINK".equals(stored.get("action"))) {
            return java.util.Optional.of(Map.of("action", String.valueOf(stored.get("action"))));
        }
        return matcher.transactionForAnchor((String) stored.get("transactionAnchorRawMessageId"))
                .map(txn -> Map.of("action", "LINK", "transactionId", txn.toString()));
    }

    @Override
    public void apply(ReviewItemView item, Map<String, Object> resolution) {
        UUID recordId = Answers.uuid(item.payload(), "parsedRecordId");
        switch (String.valueOf(resolution.get("action"))) {
            case "ADD" -> matcher.createConfirmedFrom(recordId);
            case "LINK" -> matcher.attachManually(recordId, Answers.uuid(resolution, "transactionId"));
            default -> { } // IGNORE
        }
    }

    @Override
    public boolean canUndo(ReviewItemView item) {
        return item.resolution() != null && "IGNORE".equals(item.resolution().get("action"));
    }

    @Override
    public void undo(ReviewItemView item) {
        // IGNORE changed nothing, so reopening is enough.
    }
}
