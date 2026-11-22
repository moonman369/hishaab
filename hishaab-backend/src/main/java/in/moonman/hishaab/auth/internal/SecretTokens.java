package in.moonman.hishaab.auth.internal;

import in.moonman.hishaab.shared.Ids;
import java.security.SecureRandom;
import java.util.Base64;

/** Opaque secrets: {@code <prefix>} + base64url(32 random bytes); only the SHA-256 hex is ever stored. */
final class SecretTokens {

    static final String REFRESH = "hrt_";
    static final String API = "hat_";

    private static final SecureRandom RANDOM = new SecureRandom();

    private SecretTokens() {
    }

    static String newToken(String prefix) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hash(String token) {
        return Ids.sha256Hex(token);
    }
}
