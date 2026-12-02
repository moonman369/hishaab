package in.moonman.hishaab.shared.internal;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.lang.reflect.RecordComponent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * SPEC-044: the generated API contract the apps build their clients from. Schema names are made readable
 * ({@code TransactionQuery.Item} → {@code TransactionItem}) after springdoc names them by fully qualified class
 * (so two records with the same simple name never merge); every operation documents its ProblemDetail errors and
 * its security scheme.
 */
@Configuration
class OpenApiConfig {

    static {
        // Settings values are free-form JSON (Jackson 3 JsonNode): any value, not the node class's getters.
        SpringDocUtils.getConfig().replaceWithSchema(tools.jackson.databind.JsonNode.class,
                new Schema<>().types(new java.util.LinkedHashSet<>(List.of("string", "number", "integer", "boolean",
                        "array", "object", "null"))).description("Any JSON value"));
    }

    static final String PROBLEM = "ProblemDetail";
    /** Sign-in endpoints that need no credentials (SPEC-050). */
    private static final java.util.Set<String> PUBLIC = java.util.Set.of("/api/v1/auth/mobile/google",
            "/api/v1/auth/refresh", "/api/v1/auth/logout");
    private static final String REF = "#/components/schemas/";
    private static final List<String> SUFFIXES = List.of("Controller", "Service", "Query", "Editor", "Ops");

    @Bean
    OpenAPI hishaabOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Hishaab API").version("v1").description("""
                        Personal finance backend. Money is integer paise; times are ISO-8601.

                        **Signing in here:** click **Authorize** (top right), fill in **basicAuth** with your
                        HISHAAB_LOGIN_USER / HISHAAB_LOGIN_PASSWORD, click *Authorize*, then *Close*. Leave the other
                        boxes empty: Swagger sends the first one that is filled in. Check with `GET /api/v1/auth/me`.

                        Device endpoints (`/api/v1/ingest/**`, `/api/v1/device/**`) take a phone token instead: create
                        one with `POST /api/v1/devices` and put it in **deviceToken**. A browser session after Google
                        login needs nothing here (the browser sends its cookie)."""))
                .servers(List.of(new Server().url("/"))) // stable file: no host or port in the contract
                .components(new Components()
                        // Order = order in the Authorize dialog; the password login first, as it is what you use here.
                        .addSecuritySchemes("basicAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP)
                                .scheme("basic").description("Your password login (HISHAAB_LOGIN_USER / _PASSWORD)"))
                        .addSecuritySchemes("bearerAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP)
                                .scheme("bearer").bearerFormat("JWT")
                                .description("App access token from POST /api/v1/auth/mobile/google (15 min)"))
                        .addSecuritySchemes("apiToken", new SecurityScheme().type(SecurityScheme.Type.HTTP)
                                .scheme("bearer").description("API token (hat_…) from POST /api/v1/api-tokens"))
                        .addSecuritySchemes("deviceToken", new SecurityScheme().type(SecurityScheme.Type.HTTP)
                                .scheme("bearer").description("Phone upload token (hdt_…) from POST /api/v1/devices")));
    }

    @Bean
    OpenApiCustomizer hishaabContract() {
        return api -> {
            requirePrimitives(api); // before renaming: schema keys are still class names
            renameSchemas(api);
            api.getComponents().addSchemas(PROBLEM, problemSchema());
            if (api.getPaths() != null) {
                api.getPaths().forEach(this::document);
            }
        };
    }

    // ---- errors and security (R-044-2) ----------------------------------------------------------------------

    private void document(String path, PathItem item) {
        item.readOperationsMap().forEach((method, op) -> {
            boolean device = path.startsWith("/api/v1/ingest/") || path.startsWith("/api/v1/device/")
                    || (path.equals("/api/v1/devices/me") && method == PathItem.HttpMethod.PATCH);
            boolean open = PUBLIC.contains(path);
            op.setSecurity(open ? List.of() : device ? List.of(new SecurityRequirement().addList("deviceToken"))
                    // Any one of these; basicAuth first so a stray value in another box does not shadow it.
                    : List.of(new SecurityRequirement().addList("basicAuth"), new SecurityRequirement().addList("bearerAuth"),
                            new SecurityRequirement().addList("apiToken")));
            ApiResponses responses = op.getResponses() == null ? new ApiResponses() : op.getResponses();
            error(responses, "400", "Invalid request (VALIDATION_FAILED and endpoint-specific codes)");
            error(responses, "401", "Not signed in");
            error(responses, "403", "Signed in without the needed role");
            if (path.contains("{")) {
                error(responses, "404", "Not found (e.g. TRANSACTION_NOT_FOUND)");
            }
            if (method != PathItem.HttpMethod.GET) {
                error(responses, "409", "Conflicts with the current state (e.g. REVIEW_NOT_OPEN, MERGE_MISMATCH)");
            }
            error(responses, "500", "Unexpected error (INTERNAL_ERROR)");
            op.setResponses(sorted(responses));
        });
    }

    private static void error(ApiResponses responses, String code, String description) {
        if (!responses.containsKey(code)) {
            responses.addApiResponse(code, new ApiResponse().description(description).content(new Content()
                    .addMediaType("application/problem+json", new MediaType().schema(new Schema<>().$ref(REF + PROBLEM)))));
        }
    }

    private static ApiResponses sorted(ApiResponses responses) {
        ApiResponses out = new ApiResponses();
        new TreeMap<>(responses).forEach(out::addApiResponse);
        return out;
    }

    /** RFC 9457 plus our stable {@code code} (SPEC §2.4). */
    @SuppressWarnings("rawtypes")
    private static Schema problemSchema() {
        return new ObjectSchema()
                .addProperty("type", new StringSchema().format("uri"))
                .addProperty("title", new StringSchema())
                .addProperty("status", new IntegerSchema())
                .addProperty("detail", new StringSchema())
                .addProperty("instance", new StringSchema().format("uri"))
                .addProperty("code", new StringSchema().description("Stable machine-readable error code"))
                .required(List.of("code", "status", "title"));
    }

    // ---- required fields (task B-5) -------------------------------------------------------------------------

    /**
     * Jackson writes every record component (default inclusion), and a primitive one is never null, so in a schema
     * used only by responses each primitive component is required. Reference components may be null and stay
     * optional; schemas also used by requests keep what validation declares.
     */
    @SuppressWarnings("rawtypes")
    private static void requirePrimitives(OpenAPI api) {
        if (api.getComponents() == null || api.getComponents().getSchemas() == null || api.getPaths() == null) {
            return;
        }
        Map<String, Schema> schemas = api.getComponents().getSchemas();
        List<Schema> responseRoots = new ArrayList<>();
        List<Schema> requestRoots = new ArrayList<>();
        for (PathItem item : api.getPaths().values()) {
            for (Operation op : item.readOperations()) {
                if (op.getParameters() != null) {
                    op.getParameters().stream().map(Parameter::getSchema).forEach(requestRoots::add);
                }
                if (op.getRequestBody() != null && op.getRequestBody().getContent() != null) {
                    op.getRequestBody().getContent().values().forEach(m -> requestRoots.add(m.getSchema()));
                }
                if (op.getResponses() != null) {
                    op.getResponses().values().stream().filter(r -> r.getContent() != null)
                            .forEach(r -> r.getContent().values().forEach(m -> responseRoots.add(m.getSchema())));
                }
            }
        }
        Set<String> requests = reachable(requestRoots, schemas);
        for (String name : reachable(responseRoots, schemas)) {
            Class<?> type = classFor(name);
            Schema schema = schemas.get(name);
            if (requests.contains(name) || type == null || !type.isRecord() || schema.getProperties() == null) {
                continue;
            }
            Set<String> required = new TreeSet<>(schema.getRequired() == null ? List.of() : schema.getRequired());
            for (RecordComponent c : type.getRecordComponents()) {
                if (c.getType().isPrimitive() && schema.getProperties().containsKey(c.getName())) {
                    required.add(c.getName());
                }
            }
            if (!required.isEmpty()) {
                schema.setRequired(new ArrayList<>(required));
            }
        }
    }

    /** Names of the component schemas reachable from these roots through $refs. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Set<String> reachable(List<Schema> roots, Map<String, Schema> schemas) {
        Set<String> names = new TreeSet<>();
        Set<Schema> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Schema> todo = new ArrayDeque<>();
        roots.stream().filter(Objects::nonNull).forEach(todo::add);
        while (!todo.isEmpty()) {
            Schema s = todo.pop();
            if (!seen.add(s)) {
                continue;
            }
            if (s.get$ref() != null && s.get$ref().startsWith(REF)) {
                String name = s.get$ref().substring(REF.length());
                Schema target = schemas.get(name);
                if (target != null && names.add(name)) {
                    todo.add(target);
                }
            }
            if (s.getProperties() != null) {
                ((Map<String, Schema>) s.getProperties()).values().forEach(todo::add);
            }
            if (s.getItems() != null) {
                todo.add(s.getItems());
            }
            if (s.getAdditionalProperties() instanceof Schema a) {
                todo.add(a);
            }
            for (List<Schema> list : new List[]{s.getAllOf(), s.getAnyOf(), s.getOneOf()}) {
                if (list != null) {
                    list.stream().filter(Objects::nonNull).forEach(todo::add);
                }
            }
        }
        return names;
    }

    /** {@code a.b.Outer.Inner} (the fully qualified schema name) to its class, trying {@code $} for nested types. */
    private static Class<?> classFor(String fqn) {
        String name = fqn;
        while (true) {
            try {
                return Class.forName(name, false, OpenApiConfig.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                int dot = name.lastIndexOf('.');
                if (dot < 0) {
                    return null;
                }
                name = name.substring(0, dot) + '$' + name.substring(dot + 1);
            }
        }
    }

    // ---- readable schema names -----------------------------------------------------------------------------

    @SuppressWarnings("rawtypes")
    private static void renameSchemas(OpenAPI api) {
        if (api.getComponents() == null || api.getComponents().getSchemas() == null) {
            return;
        }
        Map<String, Schema> schemas = api.getComponents().getSchemas();
        Map<String, String> renames = new HashMap<>();
        Map<String, Integer> uses = new HashMap<>();
        for (String fqn : schemas.keySet()) {
            uses.merge(friendly(fqn, false), 1, Integer::sum);
        }
        for (String fqn : schemas.keySet()) {
            String name = friendly(fqn, false);
            renames.put(fqn, uses.get(name) > 1 ? friendly(fqn, true) : name); // still unique, just longer
        }
        Map<String, Schema> renamed = new TreeMap<>();
        schemas.forEach((fqn, schema) -> renamed.put(renames.get(fqn), schema));
        api.getComponents().setSchemas(new LinkedHashMap<>(renamed));
        List<Schema> roots = new ArrayList<>(renamed.values());
        if (api.getPaths() != null) {
            for (PathItem item : api.getPaths().values()) {
                for (Operation op : item.readOperations()) {
                    if (op.getParameters() != null) {
                        op.getParameters().stream().map(Parameter::getSchema).forEach(roots::add);
                    }
                    if (op.getRequestBody() != null && op.getRequestBody().getContent() != null) {
                        op.getRequestBody().getContent().values().forEach(m -> roots.add(m.getSchema()));
                    }
                    if (op.getResponses() != null) {
                        op.getResponses().values().stream().filter(r -> r.getContent() != null)
                                .forEach(r -> r.getContent().values().forEach(m -> roots.add(m.getSchema())));
                    }
                }
            }
        }
        java.util.Set<Schema> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        roots.forEach(s -> rewrite(s, renames, seen));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void rewrite(Schema s, Map<String, String> renames, java.util.Set<Schema> seen) {
        if (s == null || !seen.add(s)) {
            return;
        }
        if (s.get$ref() != null && s.get$ref().startsWith(REF)) {
            String target = renames.get(s.get$ref().substring(REF.length()));
            if (target != null) {
                s.set$ref(REF + target);
            }
        }
        if (s.getProperties() != null) {
            ((Map<String, Schema>) s.getProperties()).values().forEach(p -> rewrite(p, renames, seen));
        }
        rewrite(s.getItems(), renames, seen);
        if (s.getAdditionalProperties() instanceof Schema a) {
            rewrite(a, renames, seen);
        }
        for (List<Schema> list : new List[]{s.getAllOf(), s.getAnyOf(), s.getOneOf()}) {
            if (list != null) {
                list.forEach(x -> rewrite(x, renames, seen));
            }
        }
        rewrite(s.getNot(), renames, seen);
    }

    /**
     * {@code in.moonman.hishaab.query.TransactionQuery$Item} → {@code TransactionItem}; an inner name that already
     * starts with its owner's base is kept ({@code SummaryQuery.Summary} → {@code Summary}). {@code full} keeps the
     * whole owner name for the rare clash.
     */
    static String friendly(String fqn, boolean full) {
        String[] parts = fqn.split("[.$]");
        List<String> types = new ArrayList<>();
        for (String p : parts) {
            if (!p.isEmpty() && Character.isUpperCase(p.charAt(0))) {
                types.add(p);
            }
        }
        if (types.isEmpty()) {
            return fqn;
        }
        if (types.size() == 1) {
            return types.getFirst();
        }
        String owner = types.get(types.size() - 2);
        String inner = types.getLast();
        if (full) {
            return owner + inner;
        }
        String base = owner;
        for (String suffix : SUFFIXES) {
            if (base.endsWith(suffix) && base.length() > suffix.length()) {
                base = base.substring(0, base.length() - suffix.length());
                break;
            }
        }
        return inner.startsWith(base) ? inner : base + inner;
    }
}
