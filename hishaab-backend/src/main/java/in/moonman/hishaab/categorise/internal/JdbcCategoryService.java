package in.moonman.hishaab.categorise.internal;

import in.moonman.hishaab.categorise.CategoryService;
import in.moonman.hishaab.categorise.internal.RuleEngine.Facts;
import in.moonman.hishaab.categorise.internal.RuleEngine.Rule;
import in.moonman.hishaab.match.OverrideService;
import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.AuditLog;
import in.moonman.hishaab.shared.Ids;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * SPEC-043. Owns {@code category}, {@code category_rule} and the category columns of {@code transaction}.
 * A category you set ({@code category_source=USER}) is never changed by rules (HLD §4.5).
 */
@Service
class JdbcCategoryService implements CategoryService {

    private static final Logger log = LoggerFactory.getLogger(JdbcCategoryService.class);
    private static final int MAX_NAME = 60;

    private final JdbcTemplate jdbc;
    private final OverrideService overrides;
    private final AuditLog audit;

    JdbcCategoryService(JdbcTemplate jdbc, OverrideService overrides, AuditLog audit) {
        this.jdbc = jdbc;
        this.overrides = overrides;
        this.audit = audit;
    }

    private record Row(UUID id, String name, UUID parentId, String icon, String colorToken) {
    }

    // ---- categories ----------------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public List<CategoryNode> tree() {
        List<Row> rows = jdbc.query("SELECT id, name, parent_id, icon, color_token FROM category ORDER BY lower(name), id",
                (rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getObject("parent_id", UUID.class), rs.getString("icon"), rs.getString("color_token")));
        List<CategoryNode> top = new ArrayList<>();
        for (Row r : rows) {
            if (r.parentId() == null) {
                List<CategoryNode> children = rows.stream().filter(c -> r.id().equals(c.parentId()))
                        .map(c -> new CategoryNode(c.id(), c.name(), c.parentId(), c.icon(), c.colorToken(), List.of()))
                        .toList();
                top.add(new CategoryNode(r.id(), r.name(), null, r.icon(), r.colorToken(), children));
            }
        }
        return top;
    }

    @Override
    @Transactional
    public CategoryNode create(CategoryInput in) {
        String name = name(in.name());
        if (in.parentId() != null) {
            requireTopLevel(load(in.parentId()));
        }
        UUID id = Ids.newId();
        try {
            jdbc.update("INSERT INTO category (id, name, parent_id, icon, color_token) VALUES (?, ?, ?, ?, ?)",
                    id, name, in.parentId(), blankToNull(in.icon()), blankToNull(in.colorToken()));
        } catch (DuplicateKeyException e) {
            throw nameTaken(name);
        }
        audit.user("category", id, "CREATE", Map.of("name", name));
        return node(id);
    }

    @Override
    @Transactional
    public CategoryNode update(UUID id, CategoryPatch p) {
        Row old = load(id);
        String name = p.name() != null ? name(p.name()) : old.name();
        UUID parent = Boolean.TRUE.equals(p.moveToTop()) ? null : p.parentId() != null ? p.parentId() : old.parentId();
        if (parent != null && !parent.equals(old.parentId())) {
            if (parent.equals(id)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CATEGORY_TOO_DEEP", "a category cannot be its own parent");
            }
            requireTopLevel(load(parent));
            if (hasChildren(id)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CATEGORY_TOO_DEEP",
                        "a category with subcategories cannot move under another (max depth 2)");
            }
        }
        try {
            jdbc.update("""
                            UPDATE category SET name = ?, parent_id = ?, icon = ?, color_token = ?, updated_at = now()
                            WHERE id = ?""",
                    name, parent, p.icon() != null ? blankToNull(p.icon()) : old.icon(),
                    p.colorToken() != null ? blankToNull(p.colorToken()) : old.colorToken(), id);
        } catch (DuplicateKeyException e) {
            throw nameTaken(name);
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("name", name);
        after.put("parentId", parent == null ? null : parent.toString());
        audit.user("category", id, "UPDATE", after);
        return node(id);
    }

    @Override
    @Transactional
    public Deleted delete(UUID id, UUID moveTo) {
        load(id);
        if (moveTo == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "'moveTo' is required (R-043-1)");
        }
        load(moveTo);
        List<UUID> subtree = new ArrayList<>(List.of(id));
        subtree.addAll(jdbc.queryForList("SELECT id FROM category WHERE parent_id = ?", UUID.class, id));
        if (subtree.contains(moveTo)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                    "'moveTo' must not be the deleted category or one of its subcategories");
        }
        String in = String.join(", ", subtree.stream().map(x -> "?").toList());
        List<Object> args = new ArrayList<>(List.of(moveTo));
        args.addAll(subtree);
        int txns = jdbc.update("UPDATE transaction SET category_id = ?, updated_at = now() WHERE category_id IN (" + in + ")",
                args.toArray());
        int rules = jdbc.update("UPDATE category_rule SET category_id = ?, updated_at = now() WHERE category_id IN ("
                + in + ")", args.toArray());
        jdbc.update("UPDATE merchant SET default_category_id = ? WHERE default_category_id IN (" + in + ")", args.toArray());
        // Your category edits follow, so a rebuild puts those transactions in moveTo too.
        List<Object> overrideArgs = new ArrayList<>(List.of(moveTo.toString()));
        overrideArgs.addAll(subtree.stream().map(UUID::toString).toList());
        jdbc.update("UPDATE user_override SET value = jsonb_set(value, '{categoryId}', to_jsonb(CAST(? AS TEXT))) "
                + "WHERE field = 'CATEGORY' AND revoked_at IS NULL AND value->>'categoryId' IN (" + in + ")",
                overrideArgs.toArray());
        jdbc.update("DELETE FROM category WHERE parent_id = ?", id);
        jdbc.update("DELETE FROM category WHERE id = ?", id);
        audit.user("category", id, "DELETE", Map.of("moveTo", moveTo.toString(), "transactionsMoved", txns,
                "rulesMoved", rules));
        log.info("event=category_deleted id={} categories={} transactionsMoved={} rulesMoved={}", id, subtree.size(),
                txns, rules);
        return new Deleted(moveTo, subtree.size(), txns, rules);
    }

    // ---- rules ---------------------------------------------------------------------------------------------

    private static final String RULE_SELECT = """
            SELECT r.id, r.match_type, r.match_value, r.category_id, r.priority, r.created_at, m.name AS merchant_name
            FROM category_rule r
            LEFT JOIN merchant m ON r.match_type IN ('MERCHANT', 'PERSON') AND m.id::text = r.match_value""";

    @Override
    @Transactional(readOnly = true)
    public List<RuleView> rules() {
        return jdbc.query(RULE_SELECT + "\nORDER BY r.priority DESC, r.match_type, lower(r.match_value), r.id",
                this::ruleView);
    }

    @Override
    @Transactional
    public RuleView createRule(RuleInput in) {
        if (in.matchType() == null) {
            throw invalid("'matchType' is required");
        }
        String value = matchValue(in.matchType(), in.matchValue());
        load(requireCategory(in.categoryId()));
        int priority = priority(in.priority());
        UUID id = Ids.newId();
        try {
            jdbc.update("INSERT INTO category_rule (id, match_type, match_value, category_id, priority) VALUES (?, ?, ?, ?, ?)",
                    id, in.matchType().name(), value, in.categoryId(), priority);
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "RULE_EXISTS", "a " + in.matchType() + " rule for this already exists");
        }
        audit.user("category_rule", id, "CREATE", Map.of("matchType", in.matchType().name(), "categoryId",
                in.categoryId().toString(), "priority", priority));
        return rule(id);
    }

    @Override
    @Transactional
    public RuleView updateRule(UUID id, RulePatch p) {
        RuleView old = rule(id);
        UUID category = p.categoryId() != null ? p.categoryId() : old.categoryId();
        load(category);
        String value = p.matchValue() != null ? matchValue(old.matchType(), p.matchValue()) : old.matchValue();
        int priority = p.priority() != null ? priority(p.priority()) : old.priority();
        try {
            jdbc.update("UPDATE category_rule SET category_id = ?, match_value = ?, priority = ?, updated_at = now() WHERE id = ?",
                    category, value, priority, id);
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "RULE_EXISTS", "a " + old.matchType() + " rule for this already exists");
        }
        audit.user("category_rule", id, "UPDATE", Map.of("categoryId", category.toString(), "priority", priority));
        return rule(id);
    }

    @Override
    @Transactional
    public void deleteRule(UUID id) {
        rule(id);
        jdbc.update("DELETE FROM category_rule WHERE id = ?", id);
        audit.user("category_rule", id, "DELETE", Map.of());
    }

    @Override
    @Transactional
    public int applyPast(UUID ruleId) {
        RuleView r = rule(ruleId);
        List<UUID> candidates = switch (r.matchType()) {
            case MERCHANT, PERSON -> jdbc.queryForList(
                    "SELECT id FROM transaction WHERE merchant_id::text = ? AND category_source <> 'USER'", UUID.class,
                    r.matchValue());
            case KEYWORD -> jdbc.queryForList("""
                            SELECT DISTINCT e.transaction_id FROM transaction_evidence e
                            JOIN parsed_record p ON p.id = e.parsed_record_id
                            JOIN transaction t ON t.id = e.transaction_id
                            WHERE t.category_source <> 'USER'
                              AND position(? IN lower(regexp_replace(p.counterparty_raw, '\\s+', ' ', 'g'))) > 0""",
                    UUID.class, RuleEngine.normalise(r.matchValue()));
        };
        int changed = 0;
        List<Rule> all = loadRules();
        for (UUID txn : candidates) {
            if (categorise(txn, all)) {
                changed++;
            }
        }
        audit.user("category_rule", ruleId, "APPLY_PAST", Map.of("changed", changed));
        return changed;
    }

    @Override
    @Transactional
    public RuleView upsertMerchantRule(UUID merchantId, UUID categoryId) {
        String type = jdbc.queryForList("SELECT type FROM merchant WHERE id = ?", String.class, merchantId).stream()
                .findFirst().orElseThrow(() -> invalid("merchant " + merchantId + " not found"));
        MatchType matchType = MatchType.valueOf(type); // MERCHANT or PERSON
        Optional<UUID> existing = jdbc.queryForList("SELECT id FROM category_rule WHERE match_type = ? AND match_value = ?",
                UUID.class, matchType.name(), merchantId.toString()).stream().findFirst();
        if (existing.isPresent()) {
            return updateRule(existing.get(), new RulePatch(categoryId, null, null));
        }
        return createRule(new RuleInput(matchType, merchantId.toString(), categoryId, null));
    }

    // ---- your choice -----------------------------------------------------------------------------------------

    @Override
    @Transactional
    public void setTransactionCategory(UUID transactionId, UUID categoryId) {
        requireTransaction(transactionId);
        load(requireCategory(categoryId));
        overrides.record(transactionId, OverrideService.Field.CATEGORY, Map.of("categoryId", categoryId.toString()));
        jdbc.update("""
                UPDATE transaction SET category_id = ?, category_source = 'USER', ai_confidence = NULL,
                       ai_model_version = NULL, updated_at = now()
                WHERE id = ?""", categoryId, transactionId);
    }

    @Override
    @Transactional
    public void clearTransactionCategory(UUID transactionId) {
        requireTransaction(transactionId);
        overrides.revoke(transactionId, OverrideService.Field.CATEGORY);
        jdbc.update("""
                UPDATE transaction SET category_id = NULL, category_source = 'NONE', updated_at = now()
                WHERE id = ? AND category_source = 'USER'""", transactionId);
        categorise(transactionId, loadRules());
    }

    // ---- the rule engine against the database ----------------------------------------------------------------

    /** R-043-4/5 (non-AI part): rules fill any category you did not set; {@code always_ask} merchants are skipped. */
    boolean categorise(UUID transactionId) {
        return categorise(transactionId, loadRules());
    }

    private boolean categorise(UUID transactionId, List<Rule> rules) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT t.merchant_id, t.category_id, t.category_source, COALESCE(m.always_ask, false) AS always_ask
                FROM transaction t LEFT JOIN merchant m ON m.id = t.merchant_id WHERE t.id = ?""", transactionId);
        if (rows.isEmpty()) {
            return false;
        }
        Map<String, Object> t = rows.getFirst();
        if ("USER".equals(t.get("category_source")) || Boolean.TRUE.equals(t.get("always_ask"))) {
            return false; // your choice wins; "always ask" merchants are asked (SPEC-061), never ruled
        }
        List<String> counterparties = jdbc.queryForList("""
                SELECT p.counterparty_raw FROM transaction_evidence e JOIN parsed_record p ON p.id = e.parsed_record_id
                WHERE e.transaction_id = ? AND p.counterparty_raw IS NOT NULL""", String.class, transactionId);
        Optional<Rule> winner = RuleEngine.winner(rules, new Facts((UUID) t.get("merchant_id"), counterparties));
        if (winner.isEmpty()) {
            return false; // no rule: AI or a question comes with SPEC-061
        }
        UUID category = winner.get().categoryId();
        if (category.equals(t.get("category_id")) && "RULE".equals(t.get("category_source"))) {
            return false;
        }
        jdbc.update("""
                UPDATE transaction SET category_id = ?, category_source = 'RULE', ai_confidence = NULL,
                       ai_model_version = NULL, updated_at = now()
                WHERE id = ? AND category_source <> 'USER'""", category, transactionId);
        log.debug("event=categorised source=RULE transactionId={} ruleId={}", transactionId, winner.get().id());
        return true;
    }

    private List<Rule> loadRules() {
        return jdbc.query("SELECT id, match_type, match_value, category_id, priority, created_at FROM category_rule",
                (rs, n) -> new Rule(rs.getObject("id", UUID.class), MatchType.valueOf(rs.getString("match_type")),
                        rs.getString("match_value"), rs.getObject("category_id", UUID.class), rs.getInt("priority"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()));
    }

    /** MerchantMerged: rules follow the surviving merchant; a duplicate rule of the same type is dropped. */
    void repointRules(UUID from, UUID into) {
        for (MatchType type : List.of(MatchType.MERCHANT, MatchType.PERSON)) {
            boolean intoHasRule = Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM category_rule WHERE match_type = ? AND match_value = ?)", Boolean.class,
                    type.name(), into.toString()));
            if (intoHasRule) {
                jdbc.update("DELETE FROM category_rule WHERE match_type = ? AND match_value = ?", type.name(), from.toString());
            } else {
                jdbc.update("UPDATE category_rule SET match_value = ?, updated_at = now() WHERE match_type = ? AND match_value = ?",
                        into.toString(), type.name(), from.toString());
            }
        }
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private String matchValue(MatchType type, String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalid("'matchValue' is required");
        }
        if (type == MatchType.KEYWORD) {
            String keyword = raw.strip().replaceAll("\\s+", " ");
            if (keyword.length() < 2 || keyword.length() > 60) {
                throw invalid("keywords must be 2-60 characters");
            }
            return keyword;
        }
        UUID merchantId;
        try {
            merchantId = UUID.fromString(raw.strip());
        } catch (IllegalArgumentException e) {
            throw invalid("'matchValue' must be a merchant id for " + type + " rules");
        }
        String merchantType = jdbc.queryForList("SELECT type FROM merchant WHERE id = ?", String.class, merchantId)
                .stream().findFirst().orElseThrow(() -> invalid("merchant " + merchantId + " not found"));
        if (!merchantType.equals(type.name())) {
            throw invalid("merchant " + merchantId + " is a " + merchantType + ", not a " + type);
        }
        return merchantId.toString();
    }

    private static int priority(Integer p) {
        int priority = p == null ? 0 : p;
        if (priority < -1000 || priority > 1000) {
            throw invalid("'priority' must be -1000..1000");
        }
        return priority;
    }

    private Row load(UUID id) {
        return jdbc.query("SELECT id, name, parent_id, icon, color_token FROM category WHERE id = ?",
                (rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getObject("parent_id", UUID.class), rs.getString("icon"), rs.getString("color_token")),
                id).stream().findFirst().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND",
                "category " + id + " not found"));
    }

    private static UUID requireCategory(UUID id) {
        if (id == null) {
            throw invalid("'categoryId' is required");
        }
        return id;
    }

    private void requireTransaction(UUID id) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM transaction WHERE id = ?)",
                Boolean.class, id))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND", "transaction " + id + " not found");
        }
    }

    private static void requireTopLevel(Row parent) {
        if (parent.parentId() != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CATEGORY_TOO_DEEP",
                    "categories nest at most two levels (R-043-2)");
        }
    }

    private boolean hasChildren(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM category WHERE parent_id = ?)",
                Boolean.class, id));
    }

    private CategoryNode node(UUID id) {
        Row r = load(id);
        List<CategoryNode> children = jdbc.query(
                "SELECT id, name, parent_id, icon, color_token FROM category WHERE parent_id = ? ORDER BY lower(name), id",
                (rs, n) -> new CategoryNode(rs.getObject("id", UUID.class), rs.getString("name"), id,
                        rs.getString("icon"), rs.getString("color_token"), List.of()), id);
        return new CategoryNode(r.id(), r.name(), r.parentId(), r.icon(), r.colorToken(), children);
    }

    private RuleView rule(UUID id) {
        return jdbc.query(RULE_SELECT + "\nWHERE r.id = ?", this::ruleView, id).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RULE_NOT_FOUND", "rule " + id + " not found"));
    }

    private RuleView ruleView(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new RuleView(rs.getObject("id", UUID.class), MatchType.valueOf(rs.getString("match_type")),
                rs.getString("match_value"), rs.getString("merchant_name"), rs.getObject("category_id", UUID.class),
                rs.getInt("priority"), rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }

    private static String name(String raw) {
        if (raw == null || raw.isBlank() || raw.strip().length() > MAX_NAME) {
            throw invalid("name must be 1-" + MAX_NAME + " characters");
        }
        return raw.strip();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static ApiException nameTaken(String name) {
        return new ApiException(HttpStatus.CONFLICT, "CATEGORY_NAME_TAKEN", "a sibling category is already called " + name);
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail);
    }
}
