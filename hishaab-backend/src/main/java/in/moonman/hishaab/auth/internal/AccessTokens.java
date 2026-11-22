package in.moonman.hishaab.auth.internal;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/**
 * R-050-3: our own short-lived access tokens (HS256 JWT, {@code HISHAAB_JWT_KEY}). Never a hard-coded key: prod
 * refuses to start without one; elsewhere a random key per start is used (tokens die with a restart).
 */
@Component
class AccessTokens {

    static final String ISSUER = "hishaab";
    static final String SCOPES = "read write admin"; // the owner may do everything
    private static final int MIN_KEY_BYTES = 32;
    private static final Logger log = LoggerFactory.getLogger(AccessTokens.class);

    record Issued(String token, Instant expiresAt) {
    }

    private final NimbusJwtEncoder encoder;
    private final NimbusJwtDecoder decoder;
    private final AuthProperties props;
    private final Clock clock;

    AccessTokens(AuthProperties props, Environment env, Clock clock) {
        this.props = props;
        this.clock = clock;
        SecretKey key = new SecretKeySpec(keyBytes(props.jwtKey(),
                Arrays.asList(env.getActiveProfiles()).contains("prod")), "HmacSHA256");
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        this.decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        this.decoder.setJwtValidator(org.springframework.security.oauth2.jwt.JwtValidators.createDefaultWithIssuer(ISSUER));
    }

    static byte[] keyBytes(String configured, boolean prod) {
        if (configured == null || configured.isBlank()) {
            if (prod) {
                throw new IllegalStateException("HISHAAB_JWT_KEY is required in prod (at least 32 bytes)");
            }
            log.warn("event=jwt_key_missing note=random_key_tokens_invalid_after_restart");
            byte[] random = new byte[MIN_KEY_BYTES];
            new SecureRandom().nextBytes(random);
            return random;
        }
        byte[] bytes = configured.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_KEY_BYTES) {
            throw new IllegalStateException("HISHAAB_JWT_KEY must be at least 32 bytes");
        }
        return bytes;
    }

    Issued issue(UUID userId, String email) {
        Instant now = clock.instant();
        Instant expires = now.plus(props.accessTokenTtl());
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER).subject(userId.toString()).claim("email", email).claim("scope", SCOPES)
                .issuedAt(now).expiresAt(expires).id(UUID.randomUUID().toString())
                .build();
        String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
        return new Issued(token, expires);
    }

    JwtDecoder decoder() {
        return decoder;
    }
}
