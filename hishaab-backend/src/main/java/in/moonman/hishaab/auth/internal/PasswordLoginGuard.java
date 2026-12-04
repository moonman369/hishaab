package in.moonman.hishaab.auth.internal;

import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Password login stays on in prod for now (Ayan, 2026-11-22; amends HLD D-14 / R-050-5), so in prod it must be
 * safe: the app refuses to start unless the user name is the allowed email and the password is at least 16
 * characters. It also requires HTTPS there (see {@link LoginThrottleFilter}). In the dev profile a short password
 * is allowed, but at least 8 characters (Ayan, 2026-12-04). Other profiles (tests) are not checked.
 */
@Component
class PasswordLoginGuard {

    static final int MIN_PROD_PASSWORD = 16;
    static final int MIN_DEV_PASSWORD = 8;
    private static final Logger log = LoggerFactory.getLogger(PasswordLoginGuard.class);

    PasswordLoginGuard(BasicAuthProperties basic, AuthProperties auth, Environment env) {
        List<String> profiles = Arrays.asList(env.getActiveProfiles());
        boolean prod = profiles.contains("prod");
        check(prod, profiles.contains("dev"), basic, auth);
        if (basic.enabled() && prod) {
            log.warn("event=password_login_enabled profile=prod note=turn_off_with_HISHAAB_PASSWORD_LOGIN=false");
        }
    }

    /** @throws IllegalStateException when the configuration is not safe for this profile */
    static void check(boolean prod, BasicAuthProperties basic, AuthProperties auth) {
        check(prod, false, basic, auth);
    }

    /** @throws IllegalStateException when the configuration is not safe for these profiles (prod wins over dev) */
    static void check(boolean prod, boolean dev, BasicAuthProperties basic, AuthProperties auth) {
        if (!basic.enabled()) {
            return;
        }
        if (!prod) {
            if (dev && (basic.password() == null || basic.password().length() < MIN_DEV_PASSWORD)) {
                throw new IllegalStateException("password login in dev needs a password of at least "
                        + MIN_DEV_PASSWORD + " characters (HISHAAB_LOGIN_PASSWORD or HISHAAB_DEV_PASSWORD)");
            }
            return;
        }
        if (auth.allowedEmail() == null || auth.allowedEmail().isBlank()) {
            throw new IllegalStateException("password login in prod needs HISHAAB_ALLOWED_EMAIL");
        }
        if (!auth.isAllowed(basic.username())) {
            throw new IllegalStateException("password login in prod: the user name must be HISHAAB_ALLOWED_EMAIL");
        }
        if (basic.password() == null || basic.password().length() < MIN_PROD_PASSWORD) {
            throw new IllegalStateException("password login in prod needs a password of at least "
                    + MIN_PROD_PASSWORD + " characters (HISHAAB_LOGIN_PASSWORD)");
        }
    }
}
