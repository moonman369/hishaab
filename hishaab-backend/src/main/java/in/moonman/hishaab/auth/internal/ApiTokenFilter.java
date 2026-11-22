package in.moonman.hishaab.auth.internal;

import in.moonman.hishaab.auth.internal.JdbcAuthStore.ApiTokenPrincipal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * R-050-7: {@code Authorization: Bearer hat_...} acts as you, limited to the token's scopes
 * ({@code SCOPE_read}/{@code write}/{@code admin}). An unknown or revoked token is a 401 right here. Not a bean.
 */
class ApiTokenFilter extends OncePerRequestFilter {

    private static final String BEARER_API = "Bearer " + SecretTokens.API;

    private final JdbcAuthStore store;

    ApiTokenFilter(JdbcAuthStore store) {
        this.store = store;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_API)) {
            chain.doFilter(request, response);
            return;
        }
        Optional<ApiTokenPrincipal> token = store.authenticateApiToken(header.substring("Bearer ".length()).strip());
        if (token.isEmpty()) {
            SecurityConfig.writeProblem(response, 401, "UNAUTHORIZED", "Unauthorized", "API token is invalid or revoked");
            return;
        }
        List<GrantedAuthority> authorities = new ArrayList<>(List.of(new SimpleGrantedAuthority("ROLE_" + Roles.USER)));
        token.get().scopes().forEach(s -> authorities.add(new SimpleGrantedAuthority("SCOPE_" + s)));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(token.get(), null, authorities));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
