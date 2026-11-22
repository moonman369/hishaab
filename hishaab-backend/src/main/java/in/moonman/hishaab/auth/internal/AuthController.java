package in.moonman.hishaab.auth.internal;

import in.moonman.hishaab.auth.internal.JdbcAuthStore.ApiTokenCreated;
import in.moonman.hishaab.auth.internal.JdbcAuthStore.ApiTokenPrincipal;
import in.moonman.hishaab.auth.internal.JdbcAuthStore.ApiTokenView;
import in.moonman.hishaab.auth.internal.JdbcAuthStore.TokenPair;
import in.moonman.hishaab.shared.Ids;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** SPEC-050 endpoints: mobile sign-in, refresh, sign-out, who am I, and API tokens. */
@RestController
class AuthController {

    record MobileLoginRequest(String idToken) {
    }

    record RefreshRequest(String refreshToken) {
    }

    record ApiTokenRequest(String name, List<String> scopes) {
    }

    /** @param method PASSWORD, GOOGLE_WEB, ACCESS_TOKEN or API_TOKEN */
    record Me(String name, String method, List<String> scopes) {
    }

    private final GoogleIdTokens google;
    private final JdbcAuthStore store;

    AuthController(GoogleIdTokens google, JdbcAuthStore store) {
        this.google = google;
        this.store = store;
    }

    /** The app's Google ID token → our access token (15 min) + refresh token (30 days). */
    @Operation(operationId = "signInWithGoogleOnMobile")
    @PostMapping("/api/v1/auth/mobile/google")
    TokenPair mobileGoogle(@RequestBody MobileLoginRequest request) {
        GoogleIdTokens.Verified who = google.verify(request == null ? null : request.idToken());
        UUID user = store.loginUser(who.email());
        return store.issuePair(user, Ids.newId());
    }

    /** R-050-4: rotation; a reused token revokes its whole family. */
    @Operation(operationId = "refreshTokens")
    @PostMapping("/api/v1/auth/refresh")
    TokenPair refresh(@RequestBody RefreshRequest request) {
        return store.refresh(request == null ? null : request.refreshToken());
    }

    /** Ends a browser session and/or a phone's refresh-token family. */
    @Operation(operationId = "signOut")
    @PostMapping("/api/v1/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@RequestBody(required = false) RefreshRequest request, HttpServletRequest http) {
        store.logout(request == null ? null : request.refreshToken());
        HttpSession session = http.getSession(false);
        if (session != null) {
            session.invalidate();
        }
    }

    @Operation(operationId = "getCurrentUser")
    @GetMapping("/api/v1/auth/me")
    Me me(Authentication auth) {
        List<String> scopes = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith("SCOPE_")).map(a -> a.substring(6)).sorted().toList();
        Object p = auth.getPrincipal();
        if (p instanceof ApiTokenPrincipal t) {
            return new Me(t.name(), "API_TOKEN", scopes);
        }
        if (auth instanceof JwtAuthenticationToken) {
            return new Me(auth.getName(), "ACCESS_TOKEN", scopes);
        }
        if (p instanceof OidcUser u) {
            return new Me(u.getEmail(), "GOOGLE_WEB", scopes);
        }
        return new Me(auth.getName(), "PASSWORD", scopes);
    }

    @Operation(operationId = "createApiToken")
    @PostMapping("/api/v1/api-tokens")
    @ResponseStatus(HttpStatus.CREATED)
    ApiTokenCreated createApiToken(@RequestBody ApiTokenRequest request) {
        return store.createApiToken(request == null ? null : request.name(), request == null ? null : request.scopes());
    }

    @Operation(operationId = "listApiTokens")
    @GetMapping("/api/v1/api-tokens")
    List<ApiTokenView> apiTokens() {
        return store.apiTokens();
    }

    @Operation(operationId = "revokeApiToken")
    @DeleteMapping("/api/v1/api-tokens/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revokeApiToken(@PathVariable UUID id) {
        store.revokeApiToken(id);
    }
}
