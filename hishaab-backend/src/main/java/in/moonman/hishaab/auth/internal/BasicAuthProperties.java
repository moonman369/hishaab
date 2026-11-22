package in.moonman.hishaab.auth.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Password login (HTTP Basic, one user). On in {@code dev} and {@code test}; in {@code prod} too for now, behind
 * {@code HISHAAB_PASSWORD_LOGIN} and HTTPS-only (Ayan, 2026-11-22). Credentials come from env vars.
 */
@ConfigurationProperties(prefix = "hishaab.security.basic-auth")
record BasicAuthProperties(boolean enabled, boolean requireHttps, String username, String password) {
}
