package in.moonman.hishaab.categorise.web;

import io.swagger.v3.oas.annotations.Operation;
import in.moonman.hishaab.categorise.CategoryService;
import in.moonman.hishaab.categorise.CategoryService.CategoryInput;
import in.moonman.hishaab.categorise.CategoryService.CategoryNode;
import in.moonman.hishaab.categorise.CategoryService.CategoryPatch;
import in.moonman.hishaab.categorise.CategoryService.Deleted;
import in.moonman.hishaab.categorise.CategoryService.RuleInput;
import in.moonman.hishaab.categorise.CategoryService.RulePatch;
import in.moonman.hishaab.categorise.CategoryService.RuleView;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** SPEC-043 {@code /api/v1/categories} and {@code /api/v1/rules}. */
@RestController
@RequestMapping("/api/v1")
class CategoryController {

    private final CategoryService categories;

    CategoryController(CategoryService categories) {
        this.categories = categories;
    }

    @Operation(operationId = "listCategories")
    @GetMapping("/categories")
    List<CategoryNode> tree() {
        return categories.tree();
    }

    @Operation(operationId = "createCategory")
    @PostMapping("/categories")
    @ResponseStatus(HttpStatus.CREATED)
    CategoryNode create(@RequestBody CategoryInput input) {
        return categories.create(input);
    }

    @Operation(operationId = "updateCategory")
    @PatchMapping("/categories/{id}")
    CategoryNode update(@PathVariable UUID id, @RequestBody CategoryPatch patch) {
        return categories.update(id, patch);
    }

    /** R-043-1: {@code moveTo} is required. */
    @Operation(operationId = "deleteCategory")
    @DeleteMapping("/categories/{id}")
    Deleted delete(@PathVariable UUID id, @RequestParam(required = false) UUID moveTo) {
        return categories.delete(id, moveTo);
    }

    @Operation(operationId = "listRules")
    @GetMapping("/rules")
    List<RuleView> rules() {
        return categories.rules();
    }

    @Operation(operationId = "createRule")
    @PostMapping("/rules")
    @ResponseStatus(HttpStatus.CREATED)
    RuleView createRule(@RequestBody RuleInput input) {
        return categories.createRule(input);
    }

    @Operation(operationId = "updateRule")
    @PatchMapping("/rules/{id}")
    RuleView updateRule(@PathVariable UUID id, @RequestBody RulePatch patch) {
        return categories.updateRule(id, patch);
    }

    @Operation(operationId = "deleteRule")
    @DeleteMapping("/rules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteRule(@PathVariable UUID id) {
        categories.deleteRule(id);
    }

    @Operation(operationId = "applyRuleToPast")
    @PostMapping("/rules/{id}/apply-past")
    Map<String, Integer> applyPast(@PathVariable UUID id) {
        return Map.of("updated", categories.applyPast(id));
    }
}
