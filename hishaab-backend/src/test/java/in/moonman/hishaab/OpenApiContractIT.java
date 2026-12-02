package in.moonman.hishaab;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.query.SummaryQuery;
import in.moonman.hishaab.query.TransactionQuery;
import in.moonman.hishaab.support.IntegrationTest;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-044: the generated contract. Writes {@code openapi/openapi.json} during {@code verify} (R-044-1); with
 * {@code -Dopenapi.check=true} (CI) it fails instead when the committed file is out of date (R-044-3).
 */
class OpenApiContractIT extends IntegrationTest {

    private static final JsonMapper SORTED = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    @Autowired
    ApplicationContext context;

    private JsonNode doc;

    @BeforeEach
    void fetch() {
        HttpResponse<String> response = getAuthenticated("/v3/api-docs");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        doc = json(response);
    }

    @Test
    void R_044_1_and_3_theContractFileIsWrittenOrChecked() throws IOException {
        String generated = normalised(doc);
        Path file = Path.of(System.getProperty("openapi.file", "openapi/openapi.json"));
        if (Boolean.parseBoolean(System.getProperty("openapi.check", "false"))) {
            assertThat(Files.exists(file)).as("openapi.json must be committed").isTrue();
            assertThat(Files.readString(file, StandardCharsets.UTF_8))
                    .as("openapi.json is out of date: run ./mvnw verify and commit openapi/openapi.json")
                    .isEqualTo(generated);
        } else {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, generated, StandardCharsets.UTF_8);
        }
    }

    @Test
    void AC_044_01_everyApiEndpointIsInTheContract() {
        RequestMappingHandlerMapping mapping = context.getBean("requestMappingHandlerMapping",
                RequestMappingHandlerMapping.class);
        Set<String> expected = new TreeSet<>();
        for (RequestMappingInfo info : mapping.getHandlerMethods().keySet()) {
            for (String pattern : info.getPatternValues()) {
                if (pattern.startsWith("/api/v1/")) {
                    info.getMethodsCondition().getMethods()
                            .forEach(m -> expected.add(m.name().toLowerCase() + " " + pattern));
                }
            }
        }
        Set<String> documented = new TreeSet<>();
        doc.path("paths").properties().forEach(p -> p.getValue().properties()
                .forEach(op -> documented.add(op.getKey() + " " + p.getKey())));

        assertThat(expected).hasSizeGreaterThanOrEqualTo(48);
        assertThat(documented).containsAll(expected);
        assertThat(documented).allMatch(d -> d.contains(" /api/v1/"));
    }

    @Test
    void R_044_2_everyOperationHasAStableIdAndDocumentedErrors() {
        Set<String> ids = new HashSet<>();
        doc.path("paths").properties().forEach(p -> p.getValue().properties().forEach(op -> {
            String where = op.getKey() + " " + p.getKey();
            String id = op.getValue().path("operationId").asString();
            assertThat(id).as(where).matches("[a-z][A-Za-z]+"); // set by hand, never springdoc's name_1
            assertThat(ids.add(id)).as("duplicate operationId " + id).isTrue();
            JsonNode responses = op.getValue().path("responses");
            for (String code : new String[]{"400", "401", "403", "500"}) {
                assertThat(responses.has(code)).as(where + " documents " + code).isTrue();
            }
            assertThat(responses.path("400").path("content").path("application/problem+json").path("schema")
                    .path("$ref").asString()).isEqualTo("#/components/schemas/ProblemDetail");
            assertThat(op.getValue().path("security").isArray()).as(where + " security").isTrue();
        }));
        assertThat(ids).contains("listTransactions", "resolveReviewItem", "getSummary", "splitTransaction");
        JsonNode me = doc.path("paths").path("/api/v1/auth/me").path("get").path("security");
        assertThat(me.get(0).has("basicAuth")).as("password login is the first way in").isTrue();
        assertThat(doc.path("components").path("securitySchemes").has("sessionCookie"))
                .as("Swagger cannot set cookies; no box for it").isFalse();
        assertThat(doc.path("paths").path("/api/v1/auth/refresh").path("post").path("security").isEmpty()).isTrue();
        assertThat(doc.path("info").path("description").asString()).contains("Authorize", "basicAuth");
    }

    @Test
    void AC_044_02_responseSchemasMirrorTheRecordsSoARemovedFieldChangesTheFile() {
        JsonNode schemas = doc.path("components").path("schemas");

        assertThat(fields(schemas.path("Summary"))).isEqualTo(components(SummaryQuery.Summary.class));
        assertThat(fields(schemas.path("TransactionItem"))).isEqualTo(components(TransactionQuery.Item.class));
        assertThat(fields(schemas.path("TransactionDetail"))).isEqualTo(components(TransactionQuery.Detail.class));
        // readable, unique names: no package names left, and same-named records stay apart
        Iterator<String> names = schemas.propertyNames().iterator();
        while (names.hasNext()) {
            assertThat(names.next()).doesNotContain(".").doesNotContain("$");
        }
        assertThat(schemas.has("TransactionAccountRef")).isTrue(); // query's own AccountRef, kept apart
        assertThat(schemas.has("JsonNode")).as("free-form JSON is 'any value', not the node class").isFalse();
        assertThat(doc.path("paths").path("/api/v1/transactions").path("get").path("responses").path("200")
                .path("content").has("application/json")).isTrue();
    }

    /**
     * Task B-5 (mobile Q-M7): Jackson writes every record component, and a primitive one is never null, so in a
     * response schema each primitive field is {@code required} (the generated clients then type money totals as
     * {@code number}, not {@code number | undefined}). Reference fields may be null and stay optional; request
     * schemas are left as validation declares them.
     */
    @Test
    void B_5_primitiveFieldsOfResponseRecordsAreRequired() {
        JsonNode schemas = doc.path("components").path("schemas");
        for (var entry : Map.of("Summary", SummaryQuery.Summary.class, "TransactionItem", TransactionQuery.Item.class)
                .entrySet()) {
            Set<String> required = new TreeSet<>(schemas.path(entry.getKey()).path("required").valueStream()
                    .map(JsonNode::asString).toList());
            Set<String> primitives = new TreeSet<>(Arrays.stream(entry.getValue().getRecordComponents())
                    .filter(c -> c.getType().isPrimitive()).map(RecordComponent::getName).toList());
            assertThat(primitives).as(entry.getKey()).isNotEmpty();
            assertThat(required).as(entry.getKey() + " required").isEqualTo(primitives);
        }
        assertThat(schemas.path("Summary").path("required").valueStream().map(JsonNode::asString).toList())
                .contains("spentPaise", "receivedPaise", "refundsPaise", "investedPaise", "pendingPaise", "pendingCount")
                .doesNotContain("lastScanAt", "groups", "from");
        assertThat(schemas.path("DeviceRegisterDeviceRequest").path("required").valueStream().map(JsonNode::asString)
                .toList()).as("request schemas unchanged").containsExactly("name");
    }

    @Test
    void theDocsNeedNoLoginButTheApiStillDoes() {
        HttpResponse<String> docs = get("/v3/api-docs");

        assertThat(docs.statusCode()).isEqualTo(200);
        assertThat(json(docs).path("paths").has("/api/v1/transactions")).isTrue();
        assertThat(get("/api/v1/transactions").statusCode()).isEqualTo(401);
    }

    @Test
    void R_044_4_swaggerUiIsOffOutsideDev() {
        assertThat(getAuthenticated("/swagger-ui/index.html").statusCode()).isEqualTo(404);
    }

    // --- helpers --------------------------------------------------------------------------------------------

    /** Key-sorted, LF-only, trailing newline: the same bytes on every machine. */
    private static String normalised(JsonNode doc) {
        Map<?, ?> tree = SORTED.convertValue(doc, Map.class);
        return SORTED.writeValueAsString(tree).replace("\r\n", "\n") + "\n";
    }

    private static Set<String> fields(JsonNode schema) {
        return new TreeSet<>(schema.path("properties").propertyNames());
    }

    private static Set<String> components(Class<? extends Record> type) {
        return new TreeSet<>(Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName).toList());
    }
}
