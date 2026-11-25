package in.moonman.hishaab.auth.internal;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where the web app lives when it is not on the API's own host (Ayan, 2026-11-25: web on
 * {@code hishaab.moonman.in}, API on {@code api.hishaab.moonman.in}). The API host must be a subdomain of it.
 *
 * @param origin e.g. {@code https://hishaab.moonman.in} ({@code HISHAAB_WEB_ORIGIN}); empty = same host, no CORS
 */
@ConfigurationProperties(prefix = "hishaab.web")
record WebProperties(String origin) {

    WebProperties {
        origin = origin == null || origin.isBlank() ? null : origin.strip();
        if (origin != null && !origin.matches("https?://[A-Za-z0-9.-]+(:\\d+)?")) {
            throw new IllegalArgumentException("HISHAAB_WEB_ORIGIN must look like https://host, with no path or wildcard");
        }
    }

    boolean separate() {
        return origin != null;
    }

    String host() {
        return URI.create(origin).getHost();
    }
}
