package in.moonman.hishaab.match;

import java.util.Map;
import java.util.UUID;

/**
 * Your edits to transactions, stored so they survive rebuilds (SPEC-034, HLD D-22). An override is anchored on the
 * transaction's earliest raw message (R-034-1) and re-applied after every reprocess. This service only records;
 * the caller (edit API, SPEC-042; categories, SPEC-043) applies the change itself.
 */
public interface OverrideService {

    enum Field { CATEGORY, KIND, NOTE, HIDE, MERGE_WITH, SPLIT, MANUAL_FIELDS, UNMERGE }

    /**
     * Records {@code value} for {@code field}; an earlier active override of the same field on the same anchor is
     * revoked (latest edit wins). Values: {@code NOTE {note}}, {@code HIDE {hidden}}, {@code KIND {kind}}, {@code CATEGORY {categoryId}}.
     *
     * @return the override id
     * @throws in.moonman.hishaab.shared.ApiException 409 {@code NO_ANCHOR} if the transaction has no evidence
     */
    UUID record(UUID transactionId, Field field, Map<String, Object> value);

    /** Revokes the active override of {@code field} for this transaction. @return how many were revoked */
    int revoke(UUID transactionId, Field field);
}
