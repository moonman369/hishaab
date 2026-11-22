package in.moonman.hishaab.auth.internal;

import in.moonman.hishaab.shared.ApiException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * Web Google login (R-050-1/2): only a verified, allowed email becomes a session; anyone else is refused before
 * anything is stored. The session carries every scope (it is you).
 */
class AllowedOidcUserService extends OidcUserService {

    private final JdbcAuthStore store;

    AllowedOidcUserService(JdbcAuthStore store) {
        this.store = store;
    }

    @Override
    public OidcUser loadUser(OidcUserRequest request) {
        OidcUser google = super.loadUser(request);
        if (!Boolean.TRUE.equals(google.getEmailVerified())) {
            throw denied();
        }
        try {
            store.loginUser(google.getEmail());
        } catch (ApiException e) {
            throw denied();
        }
        List<GrantedAuthority> authorities = new ArrayList<>(List.of(new SimpleGrantedAuthority("ROLE_" + Roles.USER)));
        for (String scope : AccessTokens.SCOPES.split(" ")) {
            authorities.add(new SimpleGrantedAuthority("SCOPE_" + scope));
        }
        return new DefaultOidcUser(authorities, google.getIdToken(), google.getUserInfo(), "email");
    }

    private static OAuth2AuthenticationException denied() {
        return new OAuth2AuthenticationException(new OAuth2Error("access_denied", "this account may not sign in", null));
    }
}
