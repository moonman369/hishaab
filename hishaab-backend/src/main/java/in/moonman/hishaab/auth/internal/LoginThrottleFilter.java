package in.moonman.hishaab.auth.internal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * In front of password login: refuses it over plain HTTP when {@code requireHttps} (prod), and answers 429 while
 * a user name or address is locked out by {@link LoginThrottle}. Not a bean (registered only in the chain).
 */
class LoginThrottleFilter extends OncePerRequestFilter {

    private final LoginThrottle throttle;
    private final boolean requireHttps;

    LoginThrottleFilter(LoginThrottle throttle, boolean requireHttps) {
        this.throttle = throttle;
        this.requireHttps = requireHttps;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Basic ", 0, 6)) {
            chain.doFilter(request, response);
            return;
        }
        if (requireHttps && !request.isSecure()) {
            SecurityConfig.writeProblem(response, 403, "HTTPS_REQUIRED", "Forbidden",
                    "Password login is only accepted over HTTPS");
            return;
        }
        if (throttle.isLocked(username(header), request.getRemoteAddr())) {
            response.setHeader("Retry-After", String.valueOf(LoginThrottle.LOCK.toSeconds()));
            SecurityConfig.writeProblem(response, 429, "TOO_MANY_ATTEMPTS", "Too Many Requests",
                    "Too many wrong passwords; try again later");
            return;
        }
        chain.doFilter(request, response);
    }

    private static String username(String header) {
        try {
            String decoded = new String(Base64.getDecoder().decode(header.substring(6).strip()), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            return colon < 0 ? decoded : decoded.substring(0, colon);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
