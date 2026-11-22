package in.moonman.hishaab.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * AC-050-2 as amended (Ayan, 2026-11-22): password login stays on in prod but only over HTTPS. Same settings as
 * {@code application-prod.yml}: HTTPS required, TLS ends at a proxy that sends {@code X-Forwarded-Proto}.
 */
@TestPropertySource(properties = {
        "hishaab.security.basic-auth.require-https=true",
        "server.forward-headers-strategy=native"})
class PasswordLoginHttpsIT extends IntegrationTest {

    @Test
    void AC_050_02_passwordLoginOverPlainHttpIsRefused() {
        HttpResponse<String> plain = send(request("/api/v1/auth/me").header("Authorization", basic(TEST_USER, TEST_PASSWORD))
                .GET().build());

        assertThat(plain.statusCode()).isEqualTo(403);
        assertThat(json(plain).path("code").asString()).isEqualTo("HTTPS_REQUIRED");
    }

    @Test
    void passwordLoginBehindAnHttpsProxyWorks() {
        HttpResponse<String> viaProxy = send(request("/api/v1/auth/me").header("Authorization", basic(TEST_USER, TEST_PASSWORD))
                .header("X-Forwarded-Proto", "https").GET().build());

        assertThat(viaProxy.statusCode()).as(viaProxy.body()).isEqualTo(200);
        assertThat(json(viaProxy).path("method").asString()).isEqualTo("PASSWORD");
    }

    @Test
    void tokensAreNotAffected() {
        assertThat(get("/actuator/health").statusCode()).isEqualTo(200);
        assertThat(send(request("/api/v1/auth/me").GET().build()).statusCode()).isEqualTo(401);
    }
}
