package in.moonman.hishaab.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import tools.jackson.databind.JsonNode;

/**
 * SPEC-050 through the API. "Google" is a test RSA key: the same signature, audience, issuer, expiry and
 * email_verified checks run as in prod, without network. Allowed email (test profile): owner@example.test.
 */
@Import(AuthIT.FakeGoogle.class)
class AuthIT extends IntegrationTest {

    static final String OWNER = "owner@example.test";
    static final KeyPair GOOGLE = rsa();
    static final KeyPair STRANGER = rsa();

    // --- AC-050-1 ----------------------------------------------------------------------------------------------

    @Test
    void AC_050_01_theAllowedEmailSignsInAndAnyoneElseIsRefusedWithoutAnyRow() {
        HttpResponse<String> ok = exchange(idToken(GOOGLE, OWNER, true, "test-android-client", 300));
        String stranger = "someone-" + UUID.randomUUID() + "@example.test";
        HttpResponse<String> refused = exchange(idToken(GOOGLE, stranger, true, "test-android-client", 300));

        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        JsonNode pair = json(ok);
        assertThat(pair.path("tokenType").asString()).isEqualTo("Bearer");
        assertThat(pair.path("refreshToken").asString()).startsWith("hrt_");
        JsonNode me = json(bearer("/api/v1/auth/me", pair.path("accessToken").asString()));
        assertThat(me.path("method").asString()).isEqualTo("ACCESS_TOKEN");
        assertThat(me.path("name").asString()).isEqualTo(OWNER);
        assertThat(me.path("scopes").values()).extracting(JsonNode::asString).containsExactly("admin", "read", "write");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_user WHERE email = ?", Integer.class, OWNER)).isEqualTo(1);

        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(json(refused).path("code").asString()).isEqualTo("ACCOUNT_NOT_ALLOWED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_user WHERE email = ?", Integer.class, stranger)).isZero();
    }

    @Test
    void R_050_02_onlyRealVerifiedGoogleTokensForOurAppAreAccepted() {
        assertThat(code(exchange(idToken(STRANGER, OWNER, true, "test-android-client", 300)), 401)).isEqualTo("INVALID_ID_TOKEN");
        assertThat(code(exchange(idToken(GOOGLE, OWNER, true, "someone-elses-app", 300)), 401)).isEqualTo("INVALID_ID_TOKEN");
        assertThat(code(exchange(idToken(GOOGLE, OWNER, false, "test-android-client", 300)), 401)).isEqualTo("INVALID_ID_TOKEN");
        assertThat(code(exchange(idToken(GOOGLE, OWNER, true, "test-android-client", -600)), 401)).isEqualTo("INVALID_ID_TOKEN");
        assertThat(code(exchange("not-a-jwt"), 401)).isEqualTo("INVALID_ID_TOKEN");
        assertThat(exchange(idToken(GOOGLE, OWNER, true, "test-web-client", 300)).statusCode()).isEqualTo(200);
    }

    @Test
    void aTamperedOrForeignAccessTokenIs401() {
        String access = json(exchange(idToken(GOOGLE, OWNER, true, "test-android-client", 300))).path("accessToken").asString();
        String[] parts = access.split("\\.");
        String tampered = parts[0] + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"sub\":\"x\",\"iss\":\"hishaab\",\"scope\":\"admin\"}".getBytes()) + "." + parts[2];

        assertThat(bearer("/api/v1/auth/me", tampered).statusCode()).isEqualTo(401);
        assertThat(bearer("/api/v1/auth/me", idToken(GOOGLE, OWNER, true, "test-android-client", 300)).statusCode())
                .as("a Google token is not our access token").isEqualTo(401);
    }

    // --- AC-050-3 ----------------------------------------------------------------------------------------------

    @Test
    void AC_050_03_reusingARotatedRefreshTokenRevokesTheWholeFamily() {
        JsonNode first = json(exchange(idToken(GOOGLE, OWNER, true, "test-android-client", 300)));
        HttpResponse<String> rotated = refresh(first.path("refreshToken").asString());
        assertThat(rotated.statusCode()).as(rotated.body()).isEqualTo(200);
        String newer = json(rotated).path("refreshToken").asString();
        assertThat(newer).isNotEqualTo(first.path("refreshToken").asString());
        assertThat(bearer("/api/v1/auth/me", json(rotated).path("accessToken").asString()).statusCode()).isEqualTo(200);

        HttpResponse<String> reused = refresh(first.path("refreshToken").asString());

        assertThat(code(reused, 401)).isEqualTo("REFRESH_TOKEN_REUSED");
        assertThat(code(refresh(newer), 401)).as("the newer token is revoked too").isEqualTo("REFRESH_TOKEN_REUSED");
        assertThat(code(refresh("hrt_unknown"), 401)).isEqualTo("INVALID_REFRESH_TOKEN");
    }

    @Test
    void signingOutEndsThePhonesTokens() {
        String refreshToken = json(exchange(idToken(GOOGLE, OWNER, true, "test-android-client", 300)))
                .path("refreshToken").asString();

        HttpResponse<String> out = postJson("/api/v1/auth/logout", "{\"refreshToken\":\"" + refreshToken + "\"}");

        assertThat(out.statusCode()).isEqualTo(204);
        assertThat(refresh(refreshToken).statusCode()).isEqualTo(401);
    }

    // --- AC-050-4 / R-050-7 --------------------------------------------------------------------------------

    @Test
    void AC_050_04_aReadScopedApiTokenCannotWrite() {
        JsonNode created = json(postJsonAuthenticated("/api/v1/api-tokens", "{\"name\":\"reports\",\"scopes\":[\"read\"]}"));
        String token = created.path("token").asString();
        assertThat(token).startsWith("hat_");

        assertThat(bearer("/api/v1/transactions?limit=1", token).statusCode()).isEqualTo(200);
        HttpResponse<String> write = send(request("/api/v1/transactions/" + UUID.randomUUID())
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"note\":\"x\"}")).build());
        assertThat(code(write, 403)).isEqualTo("FORBIDDEN");
        assertThat(bearer("/api/v1/api-tokens", token).statusCode()).as("admin only").isEqualTo(403);
        assertThat(json(bearer("/api/v1/auth/me", token)).path("method").asString()).isEqualTo("API_TOKEN");
    }

    @Test
    void writeTokensWriteAndRevokedTokensStop() {
        JsonNode created = json(postJsonAuthenticated("/api/v1/api-tokens",
                "{\"name\":\"script\",\"scopes\":[\"read\",\"write\"]}"));
        String token = created.path("token").asString();
        HttpResponse<String> write = send(request("/api/v1/transactions/" + UUID.randomUUID())
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"note\":\"x\"}")).build());
        assertThat(write.statusCode()).as("authorised; the transaction just does not exist").isEqualTo(404);

        HttpResponse<String> revoked = send(request("/api/v1/api-tokens/" + created.path("id").asString())
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD)).DELETE().build());

        assertThat(revoked.statusCode()).isEqualTo(204);
        assertThat(bearer("/api/v1/transactions?limit=1", token).statusCode()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM api_token WHERE token_hash = ?", Integer.class, token))
                .as("only the hash is stored").isZero();
        assertThat(code(postJsonAuthenticated("/api/v1/api-tokens", "{\"name\":\"x\",\"scopes\":[\"root\"]}"), 400))
                .isEqualTo("VALIDATION_FAILED");
    }

    // --- password login throttle ---------------------------------------------------------------------------

    @Test
    void repeatedWrongPasswordsAreThrottled() {
        String intruder = "intruder-" + UUID.randomUUID();
        for (int i = 0; i < LoginThrottle.MAX_FAILURES; i++) {
            assertThat(withPassword(intruder, "guess-" + i).statusCode()).isEqualTo(401);
        }

        HttpResponse<String> locked = withPassword(intruder, "anything");

        assertThat(code(locked, 429)).isEqualTo("TOO_MANY_ATTEMPTS");
        assertThat(locked.headers().firstValue("Retry-After")).isPresent();
        assertThat(withPassword(TEST_USER, TEST_PASSWORD).statusCode()).as("others are not affected").isEqualTo(200);
    }

    // --- helpers --------------------------------------------------------------------------------------------

    @TestConfiguration
    static class FakeGoogle {
        @Bean
        @Primary
        GoogleIdTokens fakeGoogleIdTokens(AuthProperties props) {
            return new GoogleIdTokens(NimbusJwtDecoder.withPublicKey((RSAPublicKey) GOOGLE.getPublic()).build(), props);
        }
    }

    static String idToken(KeyPair key, String email, boolean verified, String audience, long expiresInSeconds) {
        RSAKey jwk = new RSAKey.Builder((RSAPublicKey) key.getPublic()).privateKey((RSAPrivateKey) key.getPrivate())
                .keyID("test").build();
        NimbusJwtEncoder encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwk)));
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer("https://accounts.google.com").subject("g-" + email)
                .audience(List.of(audience)).claim("email", email).claim("email_verified", verified)
                .issuedAt(now.minusSeconds(Math.max(0, -expiresInSeconds) + 60))
                .expiresAt(now.plusSeconds(expiresInSeconds)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).keyId("test").build(),
                claims)).getTokenValue();
    }

    private static KeyPair rsa() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private HttpResponse<String> exchange(String idToken) {
        return postJson("/api/v1/auth/mobile/google", "{\"idToken\":\"" + idToken + "\"}");
    }

    private HttpResponse<String> refresh(String token) {
        return postJson("/api/v1/auth/refresh", "{\"refreshToken\":\"" + token + "\"}");
    }

    private HttpResponse<String> postJson(String path, String body) {
        return send(request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    private HttpResponse<String> bearer(String path, String token) {
        return send(request(path).header("Authorization", "Bearer " + token).GET().build());
    }

    private HttpResponse<String> withPassword(String user, String password) {
        return send(request("/api/v1/auth/me").header("Authorization", basic(user, password)).GET().build());
    }

    private static String code(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return json(response).path("code").asString();
    }
}
