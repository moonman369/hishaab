package in.moonman.hishaab;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** SPEC-044 with Swagger UI switched on (as in dev): the docs page opens without signing in. */
@TestPropertySource(properties = "springdoc.swagger-ui.enabled=true")
class SwaggerUiIT extends IntegrationTest {

    @Test
    void theDocsPageOpensWithoutALogin() {
        HttpResponse<String> page = get("/swagger-ui/index.html");
        HttpResponse<String> config = get("/v3/api-docs/swagger-config");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("swagger-ui");
        assertThat(config.statusCode()).isEqualTo(200);
        JsonNode ui = json(config);
        HttpResponse<String> init = get("/swagger-ui/swagger-initializer.js");
        assertThat(init.statusCode()).isEqualTo(200);
        assertThat(init.body()).as("?url= / ?configUrl= cannot swap the spec (Swagger UI default: off)")
                .doesNotContain("queryConfigEnabled").contains("\"persistAuthorization\" : false");
        assertThat(ui.path("persistAuthorization").asBoolean(true)).as("login not kept in localStorage").isFalse();
        assertThat(ui.path("url").asString()).isEqualTo("/v3/api-docs");
        assertThat(ui.path("validatorUrl").asString()).as("spec never sent to an outside validator").isEmpty();
        assertThat(get("/api/v1/summary").statusCode()).as("the API itself still needs a login").isEqualTo(401);
    }
}
