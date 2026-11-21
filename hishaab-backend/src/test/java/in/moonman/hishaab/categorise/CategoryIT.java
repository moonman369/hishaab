package in.moonman.hishaab.categorise;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** SPEC-043 categories through the API. Each test works on its own tagged categories. */
class CategoryIT extends IntegrationTest {

    private String tag;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
    }

    @Test
    void theDefaultTreeIsSeeded() {
        JsonNode tree = json(getAuthenticated("/api/v1/categories"));

        JsonNode food = find(tree, "Food");
        assertThat(food.path("children").values()).extracting(c -> c.path("name").asString())
                .contains("Groceries", "Eating out", "Delivery");
        assertThat(find(tree, "Bills").path("children").values()).extracting(c -> c.path("name").asString())
                .contains("Electricity", "Mobile", "Internet", "Rent");
        for (String top : List.of("Transport", "Shopping", "Health", "Entertainment", "Travel", "Education",
                "Investments", "Transfers to people", "Other")) {
            assertThat(find(tree, top)).as(top).isNotNull();
        }
    }

    @Test
    void AC_043_02_aThirdLevelIs400() {
        UUID parent = create("Top " + tag, null);
        UUID child = create("Child " + tag, parent);

        HttpResponse<String> third = post("/api/v1/categories", Map.of("name", "Grandchild " + tag,
                "parentId", child.toString()));

        assertThat(third.statusCode()).isEqualTo(400);
        assertThat(json(third).path("code").asString()).isEqualTo("CATEGORY_TOO_DEEP");
    }

    @Test
    void aCategoryWithChildrenCannotMoveUnderAnother() {
        UUID parent = create("Top " + tag, null);
        create("Child " + tag, parent);
        UUID other = create("Other top " + tag, null);

        HttpResponse<String> moved = patch("/api/v1/categories/" + parent, "{\"parentId\":\"" + other + "\"}");

        assertThat(moved.statusCode()).isEqualTo(400);
        assertThat(json(moved).path("code").asString()).isEqualTo("CATEGORY_TOO_DEEP");
    }

    @Test
    void siblingNamesAreUniqueIgnoringCaseAndRenameWorks() {
        UUID parent = create("Top " + tag, null);
        create("Snacks", parent);

        HttpResponse<String> duplicate = post("/api/v1/categories", Map.of("name", " SNACKS ", "parentId",
                parent.toString()));
        HttpResponse<String> renamed = patch("/api/v1/categories/" + parent, "{\"name\":\"Renamed " + tag + "\"}");

        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(json(duplicate).path("code").asString()).isEqualTo("CATEGORY_NAME_TAKEN");
        assertThat(renamed.statusCode()).as(renamed.body()).isEqualTo(200);
        assertThat(json(renamed).path("name").asString()).isEqualTo("Renamed " + tag);
        assertThat(json(renamed).path("children").values()).extracting(c -> c.path("name").asString())
                .containsExactly("Snacks");
    }

    @Test
    void AC_043_01_deleteMovesTransactionsAndRulesToTheTarget() {
        UUID shopping = create("Shopping " + tag, null);
        UUID clothes = create("Clothes", shopping);
        UUID other = create("Other " + tag, null);
        UUID t1 = transaction(shopping);
        UUID t2 = transaction(clothes);
        UUID rule = UUID.fromString(json(post("/api/v1/rules", Map.of("matchType", "KEYWORD",
                "matchValue", "shop " + tag, "categoryId", shopping.toString()))).path("id").asString());

        HttpResponse<String> deleted = send(request("/api/v1/categories/" + shopping + "?moveTo=" + other)
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD)).DELETE().build());

        assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(200);
        assertThat(json(deleted).path("transactionsMoved").asInt()).isEqualTo(2);
        assertThat(json(deleted).path("categoriesDeleted").asInt()).isEqualTo(2);
        assertThat(categoryOf(t1)).isEqualTo(other);
        assertThat(categoryOf(t2)).isEqualTo(other);
        assertThat(jdbc.queryForObject("SELECT category_id FROM category_rule WHERE id = ?", UUID.class, rule))
                .isEqualTo(other);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM category WHERE id IN (?, ?)", Integer.class, shopping,
                clothes)).isZero();
    }

    @Test
    void deleteNeedsAValidTarget() {
        UUID shopping = create("Shopping " + tag, null);
        UUID inside = create("Inside", shopping);

        HttpResponse<String> missing = send(request("/api/v1/categories/" + shopping)
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD)).DELETE().build());
        HttpResponse<String> intoItself = send(request("/api/v1/categories/" + shopping + "?moveTo=" + inside)
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD)).DELETE().build());

        assertThat(missing.statusCode()).isEqualTo(400);
        assertThat(intoItself.statusCode()).isEqualTo(400);
    }

    @Test
    void ruleValidation() {
        UUID cat = create("Rules " + tag, null);

        assertThat(post("/api/v1/rules", Map.of("matchType", "KEYWORD", "matchValue", "x",
                "categoryId", cat.toString())).statusCode()).isEqualTo(400);
        assertThat(post("/api/v1/rules", Map.of("matchType", "MERCHANT", "matchValue", UUID.randomUUID().toString(),
                "categoryId", cat.toString())).statusCode()).isEqualTo(400);
        assertThat(post("/api/v1/rules", Map.of("matchType", "KEYWORD", "matchValue", "ok " + tag,
                "categoryId", UUID.randomUUID().toString())).statusCode()).isEqualTo(404);
        assertThat(post("/api/v1/rules", Map.of("matchType", "KEYWORD", "matchValue", "dup " + tag,
                "categoryId", cat.toString())).statusCode()).isEqualTo(201);
        HttpResponse<String> dup = post("/api/v1/rules", Map.of("matchType", "KEYWORD", "matchValue",
                "DUP " + tag.toLowerCase(Locale.ROOT), "categoryId", cat.toString()));
        assertThat(dup.statusCode()).isEqualTo(409);
        assertThat(json(dup).path("code").asString()).isEqualTo("RULE_EXISTS");
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private UUID create(String name, UUID parent) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("name", name);
        if (parent != null) {
            body.put("parentId", parent.toString());
        }
        HttpResponse<String> response = post("/api/v1/categories", body);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return UUID.fromString(json(response).path("id").asString());
    }

    private UUID transaction(UUID category) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO transaction (id, amount_paise, direction, txn_time, channel, kind, status, category_id,
                                         category_source)
                VALUES (?, 1000, 'DR', now(), 'UPI', 'SPEND', 'CONFIRMED', ?, 'RULE')""", id, category);
        return id;
    }

    private UUID categoryOf(UUID txn) {
        return jdbc.queryForObject("SELECT category_id FROM transaction WHERE id = ?", UUID.class, txn);
    }

    private static JsonNode find(JsonNode tree, String name) {
        for (JsonNode n : tree) {
            if (n.path("name").asString().equals(name)) {
                return n;
            }
        }
        return null;
    }

    private HttpResponse<String> post(String path, Map<String, Object> body) {
        return postJsonAuthenticated(path, JSON.writeValueAsString(body));
    }

    private HttpResponse<String> patch(String path, String body) {
        return send(request(path).header("Authorization", basic(TEST_USER, TEST_PASSWORD))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(body)).build());
    }
}
