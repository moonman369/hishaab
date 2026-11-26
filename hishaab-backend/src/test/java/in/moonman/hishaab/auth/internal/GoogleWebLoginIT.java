package in.moonman.hishaab.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import in.moonman.hishaab.support.IntegrationTest;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The whole browser login, end to end, against a stand-in for Google's login server (same endpoints, a test signing
 * key): redirect, code exchange, ID token checks, allowlist, session cookie, CSRF, logout.
 */
class GoogleWebLoginIT extends IntegrationTest {

    static final String CLIENT = "test-web-client";
    static final FakeGoogle GOOGLE = FakeGoogle.start();

    @DynamicPropertySource
    static void google(DynamicPropertyRegistry r) {
        r.add("hishaab.auth.google.web-client-id", () -> CLIENT);
        r.add("hishaab.auth.google.web-client-secret", () -> "test-secret");
        r.add("hishaab.auth.google.provider-url", GOOGLE::base);
    }

    private final HttpClient browser = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();

    @Test
    void theAllowedAccountSignsInAndGetsAProtectedSession() throws Exception {
        HttpResponse<String> back = login("owner@example.test", true);
        assertThat(back.statusCode()).isEqualTo(302);
        assertThat(back.headers().firstValue("Location").orElseThrow()).endsWith("/"); // the web app

        HttpResponse<String> me = call("GET", "/api/v1/auth/me", null);
        assertThat(me.statusCode()).as(me.body()).isEqualTo(200);
        assertThat(json(me).path("method").asString()).isEqualTo("GOOGLE_WEB");
        assertThat(json(me).path("name").asString()).isEqualTo("owner@example.test");
        assertThat(GOOGLE.lastScope).contains("openid").doesNotContain("gmail");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_user WHERE email = 'owner@example.test'", Integer.class))
                .isEqualTo(1);

        // R-050-6: a write riding the session needs the XSRF-TOKEN cookie echoed in a header
        assertThat(call("POST", "/api/v1/auth/logout", null).statusCode()).isEqualTo(403);
        assertThat(call("POST", "/api/v1/auth/logout", xsrf()).statusCode()).isEqualTo(204);
        assertThat(call("GET", "/api/v1/auth/me", null).statusCode()).as("signed out").isEqualTo(401);
    }

    @Test
    void anyOtherAccountIsRefusedAndNothingIsStored() throws Exception {
        String stranger = "stranger-" + UUID.randomUUID() + "@example.test";

        HttpResponse<String> refused = login(stranger, true);

        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(json(refused).path("code").asString()).isEqualTo("ACCOUNT_NOT_ALLOWED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_user WHERE email = ?", Integer.class, stranger)).isZero();
        assertThat(call("GET", "/api/v1/auth/me", null).statusCode()).isEqualTo(401);
    }

    @Test
    void anUnverifiedEmailIsRefused() throws Exception {
        assertThat(login("owner@example.test", false).statusCode()).isEqualTo(403);
    }

    @Test
    void aForgedStateIsRefused() throws Exception {
        start();
        HttpResponse<String> forged = send(browser, "GET", "/login/oauth2/code/google?code=x&state=forged", null);
        assertThat(forged.statusCode()).isIn(302, 401, 403);
        assertThat(call("GET", "/api/v1/auth/me", null).statusCode()).isEqualTo(401);
    }

    @Test
    void thePhoneIsAcceptedWithTheWebClientsIdEvenIfItIsNotListed() {
        // the test profile lists other ids only; the web client's own id must still be an accepted audience
        assertThat(new AuthProperties(null, null, new AuthProperties.Google(CLIENT, "s", List.of("android-id"), null),
                null, null, null).googleOrEmpty().audiences()).containsExactly("android-id", CLIENT);
    }

    // --- the browser ---------------------------------------------------------------------------------------------

    private Map<String, String> start() throws Exception {
        HttpResponse<String> toGoogle = send(browser, "GET", "/oauth2/authorization/google", null);
        assertThat(toGoogle.statusCode()).isEqualTo(302);
        URI auth = URI.create(toGoogle.headers().firstValue("Location").orElseThrow());
        assertThat(auth.toString()).startsWith(GOOGLE.base() + "/auth");
        return query(auth);
    }

    private HttpResponse<String> login(String email, boolean verified) throws Exception {
        Map<String, String> q = start();
        assertThat(q).containsEntry("client_id", CLIENT).containsKeys("state", "nonce", "redirect_uri");
        GOOGLE.next(email, verified, q.get("nonce"), q.get("scope"));
        URI back = URI.create(q.get("redirect_uri") + "?code=" + GOOGLE.code + "&state=" + q.get("state"));
        return send(browser, "GET", back.getRawPath() + "?" + back.getRawQuery(), null);
    }

    private String xsrf() {
        call("GET", "/api/v1/auth/me", null); // makes sure the cookie is there
        return ((CookieManager) browser.cookieHandler().orElseThrow()).getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("XSRF-TOKEN")).findFirst().orElseThrow().getValue();
    }

    private HttpResponse<String> call(String method, String path, String xsrf) {
        try {
            return send(browser, method, path, xsrf);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private HttpResponse<String> send(HttpClient client, String method, String path, String xsrf) throws Exception {
        HttpRequest.Builder b = request(path).method(method, HttpRequest.BodyPublishers.noBody());
        if (xsrf != null) {
            b.header("X-XSRF-TOKEN", xsrf);
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, String> query(URI uri) {
        Map<String, String> q = new HashMap<>();
        for (String part : uri.getRawQuery().split("&")) {
            String[] kv = part.split("=", 2);
            q.put(kv[0], URLDecoder.decode(kv.length > 1 ? kv[1] : "", StandardCharsets.UTF_8));
        }
        return q;
    }

    /** Google's endpoints, enough for Spring's login: token exchange, keys, user info. */
    static final class FakeGoogle {
        private final HttpServer server;
        private final RSAKey key;
        volatile String code;
        volatile String email;
        volatile boolean verified;
        volatile String nonce;
        volatile String lastScope;

        private FakeGoogle(HttpServer server, RSAKey key) {
            this.server = server;
            this.key = key;
        }

        static FakeGoogle start() {
            try {
                KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
                g.initialize(2048);
                KeyPair pair = g.generateKeyPair();
                RSAKey key = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                        .privateKey((RSAPrivateKey) pair.getPrivate()).keyID("fake").build();
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                FakeGoogle google = new FakeGoogle(server, key);
                server.createContext("/token", google::token);
                server.createContext("/jwks", x -> reply(x, new JWKSet(key.toPublicJWK()).toString()));
                server.createContext("/userinfo", x -> reply(x, "{\"sub\":\"g-" + google.email + "\",\"email\":\""
                        + google.email + "\",\"email_verified\":" + google.verified + "}"));
                server.start();
                return google;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void next(String email, boolean verified, String nonce, String scope) {
            this.email = email;
            this.verified = verified;
            this.nonce = nonce;
            this.lastScope = scope;
            this.code = "code-" + UUID.randomUUID();
        }

        private void token(HttpExchange x) throws IOException {
            String form = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!form.contains("code=" + code)) {
                x.sendResponseHeaders(400, -1);
                return;
            }
            Instant now = Instant.now();
            JwtClaimsSet claims = JwtClaimsSet.builder().issuer(base()).subject("g-" + email).audience(List.of(CLIENT))
                    .issuedAt(now).expiresAt(now.plusSeconds(300)).claim("nonce", nonce).claim("email", email)
                    .claim("email_verified", verified).build();
            String idToken = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)))
                    .encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).keyId("fake").build(), claims))
                    .getTokenValue();
            reply(x, "{\"access_token\":\"at\",\"token_type\":\"Bearer\",\"expires_in\":300,"
                    + "\"scope\":\"openid email profile\",\"id_token\":\"" + idToken + "\"}");
        }

        private static void reply(HttpExchange x, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(200, bytes.length);
            x.getResponseBody().write(bytes);
            x.close();
        }
    }
}
