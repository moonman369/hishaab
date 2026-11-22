package in.moonman.hishaab.auth.internal;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * SPEC-050 settings, all from the environment (H-8: no secrets in code).
 *
 * @param allowedEmail the only person who may sign in ({@code HISHAAB_ALLOWED_EMAIL}); empty = nobody
 * @param jwtKey       HMAC key for access tokens ({@code HISHAAB_JWT_KEY}, at least 32 bytes); required in prod
 */
@ConfigurationProperties(prefix = "hishaab.auth")
record AuthProperties(String allowedEmail, String jwtKey, Google google,
                      @DefaultValue("15m") Duration accessTokenTtl, @DefaultValue("30d") Duration refreshTokenTtl,
                      @DefaultValue("/") String webSuccessUrl) {

    /**
     * @param webClientId     OAuth client for the web login ({@code HISHAAB_GOOGLE_WEB_CLIENT_ID}); empty = web login off
     * @param webClientSecret its secret ({@code HISHAAB_GOOGLE_WEB_CLIENT_SECRET})
     * @param clientIds       every client id whose ID tokens we accept (web + Android, {@code HISHAAB_GOOGLE_CLIENT_IDS})
     */
    record Google(String webClientId, String webClientSecret, List<String> clientIds) {
    }

    Google googleOrEmpty() {
        return google == null ? new Google(null, null, List.of()) : google;
    }

    boolean isAllowed(String email) {
        return allowedEmail != null && !allowedEmail.isBlank() && email != null
                && allowedEmail.strip().equalsIgnoreCase(email.strip());
    }
}
