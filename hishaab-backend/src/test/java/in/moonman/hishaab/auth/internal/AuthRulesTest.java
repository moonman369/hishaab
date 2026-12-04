package in.moonman.hishaab.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** SPEC-050 rules without the web stack: prod password-login guard, login throttle, JWT key rules. */
class AuthRulesTest {

    private static final String OWNER = "owner@example.test";
    private static final AuthProperties AUTH = new AuthProperties(OWNER, null, null, Duration.ofMinutes(15),
            Duration.ofDays(30), "/");

    // --- password login in prod (Ayan, 2026-11-22) ----------------------------------------------------------

    @Test
    void prodPasswordLoginNeedsTheAllowedEmailAndALongPassword() {
        assertThatThrownBy(() -> PasswordLoginGuard.check(true, basic(OWNER, "short-password"), AUTH))
                .hasMessageContaining("16");
        assertThatThrownBy(() -> PasswordLoginGuard.check(true, basic("admin", "a-very-long-password-123"), AUTH))
                .hasMessageContaining("HISHAAB_ALLOWED_EMAIL");
        assertThatThrownBy(() -> PasswordLoginGuard.check(true, basic(OWNER, "a-very-long-password-123"),
                new AuthProperties("", null, null, Duration.ZERO, Duration.ZERO, "/"))).hasMessageContaining("needs");
        assertThatCode(() -> PasswordLoginGuard.check(true, basic(" Owner@Example.test ", "a-very-long-password-123"), AUTH))
                .doesNotThrowAnyException();
    }

    /** Ayan, 2026-12-04: a short password is fine for local development, but not shorter than 8 characters. */
    @Test
    void devPasswordLoginNeedsAtLeastEightCharacters() {
        assertThatThrownBy(() -> PasswordLoginGuard.check(false, true, basic("dev", "1234567"), AUTH))
                .hasMessageContaining("8");
        assertThatCode(() -> PasswordLoginGuard.check(false, true, basic("dev", "12345678"), AUTH))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> PasswordLoginGuard.check(true, true, basic(OWNER, "12345678"), AUTH))
                .as("prod still needs 16, even with the dev profile also active").hasMessageContaining("16");
        assertThatCode(() -> PasswordLoginGuard.check(false, true, new BasicAuthProperties(false, true, null, null), AUTH))
                .as("password login off").doesNotThrowAnyException();
    }

    @Test
    void outsideProdOrWhenOffTheGuardStaysQuiet() {
        assertThatCode(() -> PasswordLoginGuard.check(false, basic("test-user", "x"), AUTH)).doesNotThrowAnyException();
        assertThatCode(() -> PasswordLoginGuard.check(true, new BasicAuthProperties(false, true, null, null), AUTH))
                .doesNotThrowAnyException();
    }

    // --- throttle ----------------------------------------------------------------------------------------------

    @Test
    void fiveWrongPasswordsLockThatNameFromThatAddressForAWhile() {
        MutableClock clock = new MutableClock();
        LoginThrottle throttle = new LoginThrottle(clock);
        for (int i = 0; i < LoginThrottle.MAX_FAILURES - 1; i++) {
            throttle.failure("Owner@example.test", "10.0.0.9");
        }
        assertThat(throttle.isLocked("owner@example.test", "10.0.0.9")).isFalse();

        throttle.failure("owner@example.test", "10.0.0.9");

        assertThat(throttle.isLocked("OWNER@example.test", "10.0.0.9")).isTrue();
        assertThat(throttle.isLocked("owner@example.test", "192.168.1.5")).as("you, elsewhere").isFalse();
        clock.advance(LoginThrottle.LOCK.plusSeconds(1));
        assertThat(throttle.isLocked("owner@example.test", "10.0.0.9")).isFalse();
    }

    @Test
    void oldFailuresFallOutOfTheWindowAndSuccessResets() {
        MutableClock clock = new MutableClock();
        LoginThrottle throttle = new LoginThrottle(clock);
        for (int i = 0; i < 4; i++) {
            throttle.failure("u", "a");
        }
        clock.advance(LoginThrottle.WINDOW.plusSeconds(1));
        throttle.failure("u", "a");
        assertThat(throttle.isLocked("u", "a")).isFalse();

        for (int i = 0; i < 3; i++) {
            throttle.failure("u", "a");
        }
        throttle.success("u", "a");
        throttle.failure("u", "a");
        assertThat(throttle.isLocked("u", "a")).isFalse();
    }

    // --- R-050-3 JWT key -----------------------------------------------------------------------------------

    @Test
    void jwtKeyIsRequiredInProdAndMustBeLongEnough() {
        assertThatThrownBy(() -> AccessTokens.keyBytes("", true)).hasMessageContaining("required in prod");
        assertThatThrownBy(() -> AccessTokens.keyBytes("too-short", false)).hasMessageContaining("32 bytes");
        assertThat(AccessTokens.keyBytes(null, false)).hasSize(32); // dev: random per start
        assertThat(AccessTokens.keyBytes("x".repeat(40), true)).hasSize(40);
    }

    @Test
    void theCsrfCookieIsReadableByTheWebAppAndTheOriginIsExact() {
        var repository = SecurityConfig.csrfCookies(new WebProperties("https://hishaab.example"));
        var request = new MockHttpServletRequest();
        request.setSecure(true);
        var response = new MockHttpServletResponse();

        repository.saveToken(repository.generateToken(request), request, response);

        assertThat(response.getHeader("Set-Cookie")).startsWith("XSRF-TOKEN=")
                .contains("Domain=hishaab.example", "Secure").doesNotContain("HttpOnly");
        assertThat(response.getCookie("XSRF-TOKEN").getAttribute("SameSite")).isEqualTo("Lax");
        assertThat(new WebProperties(" ").separate()).isFalse();
        for (String bad : List.of("*", "https://*.example", "https://hishaab.example/", "hishaab.example")) {
            assertThatThrownBy(() -> new WebProperties(bad)).hasMessageContaining("HISHAAB_WEB_ORIGIN");
        }
    }

    @Test
    void onlyTheAllowedEmailIsAllowed() {
        assertThat(AUTH.isAllowed("OWNER@example.test")).isTrue();
        assertThat(AUTH.isAllowed("someone@example.test")).isFalse();
        assertThat(new AuthProperties(null, null, null, null, null, null).isAllowed(OWNER)).isFalse();
        assertThat(AUTH.googleOrEmpty().clientIds()).isEqualTo(List.of());
    }

    private static BasicAuthProperties basic(String user, String password) {
        return new BasicAuthProperties(true, true, user, password);
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-11-22T06:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
