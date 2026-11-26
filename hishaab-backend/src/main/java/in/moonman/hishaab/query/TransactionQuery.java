package in.moonman.hishaab.query;

import in.moonman.hishaab.shared.Channel;
import in.moonman.hishaab.shared.Direction;
import in.moonman.hishaab.shared.Source;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.annotation.JsonSerialize;

/**
 * SPEC-040: read-only transaction lists and detail for the UI and the chat tools. All filtering happens in SQL
 * (R-040-1); paging is keyset-based and stable per sort (R-040-2). Money is paise (H-1).
 */
public interface TransactionQuery {

    Set<String> KINDS = Set.of("SPEND", "INCOME", "TRANSFER", "REFUND", "CC_PAYMENT", "REVERSAL", "INVESTMENT");
    Set<String> STATUSES = Set.of("CONFIRMED", "PENDING", "HIDDEN");
    Set<String> CATEGORY_SOURCES = Set.of("USER", "RULE", "AI", "NONE");
    Set<String> DEFAULT_STATUSES = Set.of("CONFIRMED", "PENDING");

    /** Which kinds of message prove the transaction: only SMS, only email, or both. */
    enum SourceFilter { SMS, EMAIL, BOTH }

    enum Sort { TIME_DESC, TIME_ASC, AMOUNT_DESC, AMOUNT_ASC, MERCHANT_ASC }

    /**
     * R-040-4: these names are the filter contract the UI's {@code packages/core} must use. Empty sets / nulls =
     * no filter, except {@code statuses}, which defaults to {@link #DEFAULT_STATUSES} (AC-040-3).
     *
     * @param from inclusive IST date
     * @param to   inclusive IST date
     * @param q    case-insensitive text in merchant name, note or ref number
     */
    record Filter(LocalDate from, LocalDate to, Direction direction, Set<String> kinds, Set<UUID> accountIds,
                  Set<UUID> categoryIds, Set<UUID> merchantIds, Long minPaise, Long maxPaise, Set<Channel> channels,
                  SourceFilter source, Set<String> statuses, Set<String> categorySources, String q) {

        public static Filter none() {
            return new Filter(null, null, null, Set.of(), Set.of(), Set.of(), Set.of(), null, null, Set.of(), null,
                    Set.of(), Set.of(), null);
        }
    }

    record AccountRef(UUID id, String nickname) {
    }

    record MerchantRef(UUID id, String name, String type) {
    }

    record CategoryRef(UUID id, String name) {
    }

    record Item(UUID id, long amountPaise, Direction direction, String kind, String status,
                @JsonSerialize(using = IstDateTimeSerializer.class) OffsetDateTime txnTime,
                AccountRef account, MerchantRef merchant, CategoryRef category, String categorySource,
                Channel channel, String refNo, List<Source> sources, long openReviewCount, UUID parentId) {
    }

    record Page(List<Item> items, String nextCursor) {
    }

    /** One message proving the transaction, with its raw text (never logged, H-6). */
    record Evidence(UUID evidenceId, String rawMessageId, Source source, String sender, Instant receivedAt, String body,
                    String matchMethod, String templateId) {
    }

    record HistoryEntry(Instant at, String actor, String action, Map<String, Object> before,
                        Map<String, Object> after) {
    }

    record LinkedTxn(UUID id, String kind, long amountPaise, Direction direction,
                     @JsonSerialize(using = IstDateTimeSerializer.class) OffsetDateTime txnTime) {
    }

    /** One part of a split, as shown on its parent. */
    record Part(UUID id, long amountPaise, CategoryRef category, String note) {
    }

    /**
     * @param parts the parts when this transaction was split (it is then HIDDEN; its parts count instead); empty
     *              otherwise. A part has {@code transaction.parentId} set and no evidence of its own.
     */
    record Detail(Item transaction, String note, LinkedTxn linkedTxn, List<Evidence> evidence,
                  List<HistoryEntry> history, List<Part> parts) {
    }

    /**
     * @param limit  1–200
     * @param cursor from a previous page of the same sort, or null
     * @throws in.moonman.hishaab.shared.ApiException 400 {@code VALIDATION_FAILED} / {@code INVALID_CURSOR}
     */
    Page list(Filter filter, Sort sort, int limit, String cursor);

    /** @throws in.moonman.hishaab.shared.ApiException 404 {@code TRANSACTION_NOT_FOUND} */
    Detail get(UUID id);
}
