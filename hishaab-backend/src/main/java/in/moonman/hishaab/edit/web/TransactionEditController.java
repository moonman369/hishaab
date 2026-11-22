package in.moonman.hishaab.edit.web;

import io.swagger.v3.oas.annotations.Operation;
import in.moonman.hishaab.categorise.CategoryService;
import in.moonman.hishaab.match.TransactionEditor;
import in.moonman.hishaab.match.TransactionEditor.SplitPart;
import in.moonman.hishaab.query.TransactionQuery;
import in.moonman.hishaab.query.TransactionQuery.Detail;
import in.moonman.hishaab.shared.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * SPEC-042 edit API. Each request is one transaction: every change in it succeeds or none does. Fields left out of
 * a PATCH are unchanged; {@code "note": null} clears the note.
 */
@RestController
@RequestMapping("/api/v1/transactions")
class TransactionEditController {

    private static final Set<String> PATCH_FIELDS = Set.of("categoryId", "categoryScope", "applyPast", "kind", "note",
            "hidden");

    private final TransactionEditor editor;
    private final CategoryService categories;
    private final TransactionQuery query;

    TransactionEditController(TransactionEditor editor, CategoryService categories, TransactionQuery query) {
        this.editor = editor;
        this.categories = categories;
        this.query = query;
    }

    /** {@code {categoryId?, categoryScope?: "THIS"|"ALWAYS", applyPast?, kind?, note?, hidden?}}. */
    @Operation(operationId = "updateTransaction")
    @PatchMapping("/{id}")
    @Transactional
    public Detail patch(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        editor.requireEditable(id);
        for (String key : body.keySet()) {
            if (!PATCH_FIELDS.contains(key)) {
                throw invalid("unknown field '" + key + "'");
            }
        }
        if (body.containsKey("kind")) {
            editor.setKind(id, string(body, "kind"));
        }
        if (body.containsKey("note")) {
            editor.setNote(id, string(body, "note"));
        }
        if (body.containsKey("hidden")) {
            editor.setHidden(id, bool(body, "hidden"));
        }
        if (body.containsKey("categoryId")) {
            UUID category = uuid(body.get("categoryId"), "categoryId");
            if (category == null) {
                categories.clearTransactionCategory(id);
            } else {
                categories.setTransactionCategory(id, category);
                String scope = body.get("categoryScope") == null ? "THIS" : string(body, "categoryScope");
                if (!scope.equals("THIS") && !scope.equals("ALWAYS")) {
                    throw invalid("'categoryScope' must be THIS or ALWAYS");
                }
                if (scope.equals("ALWAYS")) { // R-042-2
                    UUID merchant = editor.merchantOf(id).orElseThrow(() ->
                            invalid("this transaction has no merchant to make an 'always' rule for"));
                    CategoryService.RuleView rule = categories.upsertMerchantRule(merchant, category);
                    if (body.containsKey("applyPast") && bool(body, "applyPast")) {
                        categories.applyPast(rule.id()); // never a category you set yourself
                    }
                }
            }
        } else if (body.containsKey("categoryScope") || body.containsKey("applyPast")) {
            throw invalid("'categoryScope' and 'applyPast' need 'categoryId'");
        }
        return query.get(id);
    }

    /** {@code {parts:[{amountPaise, categoryId?, note?}]}} → {@code {transactionId, partIds}}. */
    @Operation(operationId = "splitTransaction")
    @PostMapping("/{id}/split")
    @SuppressWarnings("unchecked")
    public Map<String, Object> split(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        if (!(body.get("parts") instanceof List<?> list)) {
            throw invalid("'parts' is required");
        }
        List<SplitPart> parts = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) {
                throw invalid("each part must be an object");
            }
            Map<String, Object> part = (Map<String, Object>) m;
            if (!(part.get("amountPaise") instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue())) {
                throw invalid("each part needs a whole 'amountPaise'");
            }
            parts.add(new SplitPart(n.longValue(), uuid(part.get("categoryId"), "categoryId"),
                    part.get("note") == null ? null : part.get("note").toString()));
        }
        return Map.of("transactionId", id, "partIds", editor.split(id, parts));
    }

    /** {@code {ids:[a, b]}} → the surviving transaction. */
    @Operation(operationId = "mergeTransactions")
    @PostMapping("/merge")
    public Detail merge(@RequestBody Map<String, Object> body) {
        List<UUID> ids = uuids(body.get("ids"), "ids");
        if (ids.size() != 2) {
            throw invalid("'ids' must name exactly two transactions");
        }
        return query.get(editor.merge(ids.get(0), ids.get(1)));
    }

    /** {@code {evidenceIds:[...]}} → {@code {transactionId, newTransactionId}}. */
    @Operation(operationId = "unmergeTransaction")
    @PostMapping("/{id}/unmerge")
    public Map<String, Object> unmerge(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        UUID created = editor.unmerge(id, uuids(body.get("evidenceIds"), "evidenceIds"));
        return Map.of("transactionId", id, "newTransactionId", created);
    }

    private static List<UUID> uuids(Object v, String name) {
        if (!(v instanceof List<?> list)) {
            throw invalid("'" + name + "' must be a list of ids");
        }
        List<UUID> ids = new ArrayList<>();
        for (Object o : list) {
            UUID id = uuid(o, name);
            if (id == null) {
                throw invalid("'" + name + "' must not contain null");
            }
            ids.add(id);
        }
        return ids;
    }

    private static UUID uuid(Object v, String name) {
        if (v == null) {
            return null;
        }
        try {
            return UUID.fromString(v.toString());
        } catch (IllegalArgumentException e) {
            throw invalid("'" + name + "' must be a UUID");
        }
    }

    private static String string(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v != null && !(v instanceof String)) {
            throw invalid("'" + key + "' must be a string");
        }
        return (String) v;
    }

    private static boolean bool(Map<String, Object> body, String key) {
        if (!(body.get(key) instanceof Boolean b)) {
            throw invalid("'" + key + "' must be true or false");
        }
        return b;
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail);
    }
}
