package in.moonman.hishaab.categorise;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * SPEC-043: your categories (nested, max depth 2) and the rules that assign them. Nothing here ever overwrites a
 * category you set on a transaction (HLD §4.5): rules only fill {@code NONE}/{@code AI}/{@code RULE} categories.
 */
public interface CategoryService {

    enum MatchType { MERCHANT, PERSON, KEYWORD }

    record CategoryNode(UUID id, String name, UUID parentId, String icon, String colorToken,
                        List<CategoryNode> children) {
    }

    record CategoryInput(String name, UUID parentId, String icon, String colorToken) {
    }

    /** Partial update: null = unchanged; {@code moveToTop=true} clears the parent. */
    record CategoryPatch(String name, UUID parentId, Boolean moveToTop, String icon, String colorToken) {
    }

    /** What a delete moved into {@code moveTo}. */
    record Deleted(UUID movedTo, int categoriesDeleted, int transactionsMoved, int rulesMoved) {
    }

    /**
     * @param matchValue   merchant id (MERCHANT / PERSON) or keyword (KEYWORD)
     * @param merchantName for MERCHANT / PERSON rules, the merchant's current name
     */
    record RuleView(UUID id, MatchType matchType, String matchValue, String merchantName, UUID categoryId,
                    int priority, Instant createdAt) {
    }

    record RuleInput(MatchType matchType, String matchValue, UUID categoryId, Integer priority) {
    }

    record RulePatch(UUID categoryId, Integer priority, String matchValue) {
    }

    // ---- categories ----------------------------------------------------------------------------------------

    /** Top-level categories with their children, by name. */
    List<CategoryNode> tree();

    /** 400 {@code CATEGORY_TOO_DEEP} (R-043-2), 409 {@code CATEGORY_NAME_TAKEN}, 404 {@code CATEGORY_NOT_FOUND}. */
    CategoryNode create(CategoryInput input);

    CategoryNode update(UUID id, CategoryPatch patch);

    /**
     * R-043-1: the category and its subcategories go; their transactions, rules, merchant defaults and your
     * category edits move to {@code moveTo} (which must exist and lie outside the deleted subtree).
     */
    Deleted delete(UUID id, UUID moveTo);

    // ---- rules ---------------------------------------------------------------------------------------------

    List<RuleView> rules();

    /** 400 {@code VALIDATION_FAILED} (bad merchant / keyword), 409 {@code RULE_EXISTS}. */
    RuleView createRule(RuleInput input);

    RuleView updateRule(UUID id, RulePatch patch);

    void deleteRule(UUID id);

    /**
     * Re-categorises existing transactions this rule matches, by the full rule precedence (R-043-3), except those
     * whose category you set. @return how many changed
     */
    int applyPast(UUID ruleId);

    /**
     * "Always" for a merchant or person (SPEC-042 / SPEC-061): creates its rule, or points the existing one at
     * {@code categoryId}. The rule type follows the merchant's type.
     */
    RuleView upsertMerchantRule(UUID merchantId, UUID categoryId);

    // ---- your choice for one transaction -------------------------------------------------------------------

    /**
     * Your category for one transaction: {@code category_source=USER} plus a {@code CATEGORY} override so it
     * survives rebuilds (AC-034-1). 404 {@code TRANSACTION_NOT_FOUND} / {@code CATEGORY_NOT_FOUND}.
     */
    void setTransactionCategory(UUID transactionId, UUID categoryId);

    /** Withdraws your choice; the rules decide again. */
    void clearTransactionCategory(UUID transactionId);
}
