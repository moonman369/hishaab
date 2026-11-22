package in.moonman.hishaab.auth.internal;

import in.moonman.hishaab.shared.ApiException;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

/**
 * R-050-2: a Google ID token is accepted only if Google signed it, it is for one of our client ids, it has not
 * expired, and its email is verified. Google's keys are fetched on first use (no network at start-up).
 */
@Component
class GoogleIdTokens {

    static final String GOOGLE_JWKS = "https://www.googleapis.com/oauth2/v3/certs";
    static final Set<String> GOOGLE_ISSUERS = Set.of("accounts.google.com", "https://accounts.google.com");

    record Verified(String email, String subject) {
    }

    private final JwtDecoder decoder;
    private final List<String> clientIds;

    @org.springframework.beans.factory.annotation.Autowired
    GoogleIdTokens(AuthProperties props) {
        this(NimbusJwtDecoder.withJwkSetUri(GOOGLE_JWKS).build(), props);
    }

    /** For tests: the same checks against another key set. */
    GoogleIdTokens(JwtDecoder signatureDecoder, AuthProperties props) {
        this.clientIds = props.googleOrEmpty().clientIds() == null ? List.of() : props.googleOrEmpty().clientIds();
        OAuth2TokenValidator<Jwt> rules = new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(),
                jwt -> GOOGLE_ISSUERS.contains(String.valueOf(jwt.getClaims().get("iss")))
                        ? OAuth2TokenValidatorResult.success() : failure("not issued by Google"),
                jwt -> jwt.getAudience() != null && jwt.getAudience().stream().anyMatch(clientIds::contains)
                        ? OAuth2TokenValidatorResult.success() : failure("not issued for this app"));
        if (signatureDecoder instanceof NimbusJwtDecoder nimbus) {
            nimbus.setJwtValidator(rules);
        }
        this.decoder = signatureDecoder;
    }

    /** @throws ApiException 401 {@code INVALID_ID_TOKEN} */
    Verified verify(String idToken) {
        if (idToken == null || idToken.isBlank() || clientIds.isEmpty()) {
            throw invalid();
        }
        Jwt jwt;
        try {
            jwt = decoder.decode(idToken);
        } catch (JwtException e) {
            throw invalid();
        }
        Object verified = jwt.getClaims().get("email_verified");
        String email = jwt.getClaimAsString("email");
        if (email == null || !(Boolean.TRUE.equals(verified) || "true".equals(String.valueOf(verified)))) {
            throw invalid();
        }
        return new Verified(email, jwt.getSubject());
    }

    private static OAuth2TokenValidatorResult failure(String why) {
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", why, null));
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_ID_TOKEN", "the Google sign-in could not be verified");
    }
}
