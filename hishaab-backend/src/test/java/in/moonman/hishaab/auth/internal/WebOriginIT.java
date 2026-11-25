package in.moonman.hishaab.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** Web app on hishaab.example, API on api.hishaab.example: only that origin may call from a browser. */
@TestPropertySource(properties = "hishaab.web.origin=https://hishaab.example")
class WebOriginIT extends IntegrationTest {

    private HttpResponse<String> preflight(String origin, String method) {
        return send(request("/api/v1/transactions/00000000-0000-0000-0000-000000000000").header("Origin", origin)
                .header("Access-Control-Request-Method", method)
                .header("Access-Control-Request-Headers", "content-type,x-xsrf-token")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build());
    }

    @Test
    void theWebAppMayCallWithItsCookies() {
        HttpResponse<String> r = preflight("https://hishaab.example", "PATCH");

        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Access-Control-Allow-Origin")).contains("https://hishaab.example");
        assertThat(r.headers().firstValue("Access-Control-Allow-Credentials")).contains("true");
        HttpResponse<String> call = send(request("/api/v1/auth/me").header("Origin", "https://hishaab.example").GET().build());
        assertThat(call.statusCode()).as("CORS is not a login").isEqualTo(401);
        assertThat(call.headers().firstValue("Access-Control-Allow-Origin")).contains("https://hishaab.example");
    }

    @Test
    void anyOtherOriginIsRefused() {
        for (String origin : new String[]{"https://evil.example", "http://hishaab.example",
                "https://hishaab.example.evil.example", "https://x.hishaab.example", "null"}) {
            HttpResponse<String> r = preflight(origin, "PATCH");
            assertThat(r.statusCode()).as(origin).isEqualTo(403);
            assertThat(r.headers().firstValue("Access-Control-Allow-Origin")).as(origin).isEmpty();
        }
    }

    @Test
    void callersWithoutAnOriginAreNotAffected() {
        assertThat(getAuthenticated("/api/v1/auth/me").statusCode()).isEqualTo(200);
    }
}
