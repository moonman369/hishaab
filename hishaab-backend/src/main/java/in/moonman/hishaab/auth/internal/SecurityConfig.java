package in.moonman.hishaab.auth.internal;

import in.moonman.hishaab.device.DeviceService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.util.StringUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * SPEC-050. One chain, several ways in:
 * <ul>
 *   <li>{@code Bearer hdt_…} — a phone, role DEVICE only (SPEC-010);</li>
 *   <li>{@code Bearer hat_…} — an API token, you within its scopes (R-050-7);</li>
 *   <li>{@code Bearer <jwt>} — the app's access token from the mobile exchange (R-050-3);</li>
 *   <li>Google login in the browser — a session cookie, CSRF-protected (R-050-6), only when configured;</li>
 *   <li>password (HTTP Basic) — kept in prod for now, throttled and HTTPS-only there (Ayan, 2026-11-22).</li>
 * </ul>
 * Scopes: GET needs {@code read}, other methods {@code write}, {@code /admin/**} and API-token management
 * {@code admin}. Everyone signed in as you except an API token has all three. Failures are ProblemDetails.
 */
@Configuration
class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, BasicAuthProperties basic, AuthProperties props,
                                    DeviceService devices, JdbcAuthStore store, AccessTokens access,
                                    LoginThrottle throttle, WebProperties web) throws Exception {
        if (web.separate()) {
            http.cors(c -> c.configurationSource(cors(web)));
        }
        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfCookies(web))
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        // R-050-6: only browser sessions need it; token and password requests carry Authorization.
                        .requireCsrfProtectionMatcher(req -> !SAFE_METHODS.contains(req.getMethod())
                                && req.getHeader("Authorization") == null && req.getSession(false) != null))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .requestCache(c -> c.requestCache(new NullRequestCache())) // API calls never start a session
                .addFilterBefore(new DeviceTokenFilter(devices), BasicAuthenticationFilter.class)
                .addFilterBefore(new ApiTokenFilter(store), BasicAuthenticationFilter.class)
                .addFilterBefore(new LoginThrottleFilter(throttle, basic.requireHttps()), BasicAuthenticationFilter.class)
                .addFilterAfter(new CsrfCookieFilter(), BasicAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/mobile/google", "/api/v1/auth/refresh",
                                "/api/v1/auth/logout").permitAll()
                        .requestMatchers("/oauth2/**", "/login/oauth2/**").permitAll()
                        // SPEC-044: the API docs are readable without signing in (calls made from them still need
                        // a login, via "Authorize"). Swagger UI exists only in dev; prod turns the docs off.
                        .requestMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs",
                                "/v3/api-docs/**").permitAll()
                        // R-010-3: a device may only upload SMS, read its config and update itself.
                        .requestMatchers("/api/v1/ingest/**", "/api/v1/device/**").hasRole(Roles.DEVICE)
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/devices/me").hasRole(Roles.DEVICE)
                        .requestMatchers("/api/v1/admin/**", "/api/v1/api-tokens", "/api/v1/api-tokens/**")
                        .access(you("admin"))
                        .requestMatchers(HttpMethod.GET, "/**").access(you("read"))
                        .requestMatchers(HttpMethod.HEAD, "/**").access(you("read"))
                        .anyRequest().access(you("write")))
                .oauth2ResourceServer(o -> o
                        .bearerTokenResolver(request -> {
                            String token = new DefaultBearerTokenResolver().resolve(request);
                            return token == null || token.startsWith("hdt_") || token.startsWith(SecretTokens.API)
                                    ? null : token; // device and API tokens are handled by their own filters
                        })
                        .jwt(j -> j.decoder(access.decoder()).jwtAuthenticationConverter(jwt -> {
                            List<GrantedAuthority> authorities = new ArrayList<>(
                                    List.of(new SimpleGrantedAuthority("ROLE_" + Roles.USER)));
                            String scope = jwt.getClaimAsString("scope");
                            if (scope != null) {
                                for (String s : scope.split(" ")) {
                                    authorities.add(new SimpleGrantedAuthority("SCOPE_" + s));
                                }
                            }
                            return new JwtAuthenticationToken(jwt, authorities, jwt.getClaimAsString("email"));
                        }))
                        .authenticationEntryPoint((req, res, ex) -> writeProblem(res, 401, "UNAUTHORIZED",
                                "Unauthorized", "Access token is invalid or expired")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> writeProblem(res, 401, "UNAUTHORIZED",
                                "Unauthorized", "Authentication is required"))
                        .accessDeniedHandler((req, res, ex) -> writeProblem(res, 403, "FORBIDDEN",
                                "Forbidden", "Access is denied")))
                .formLogin(f -> f.disable())
                .logout(l -> l.disable());
        if (basic.enabled()) {
            http.httpBasic(b -> b.authenticationEntryPoint((req, res, ex) -> {
                res.setHeader("WWW-Authenticate", "Basic realm=\"hishaab\"");
                writeProblem(res, 401, "UNAUTHORIZED", "Unauthorized", "Authentication is required");
            }));
        }
        AuthProperties.Google google = props.googleOrEmpty();
        if (StringUtils.hasText(google.webClientId())) {
            var builder = CommonOAuth2Provider.GOOGLE.getBuilder("google")
                    .clientId(google.webClientId()).clientSecret(google.webClientSecret())
                    .scope("openid", "email", "profile"); // R-050-2a: identity only, never Gmail
            if (StringUtils.hasText(google.providerUrl())) { // tests: a stand-in server with Google's endpoints
                String base = google.providerUrl().strip();
                builder.authorizationUri(base + "/auth").tokenUri(base + "/token").jwkSetUri(base + "/jwks")
                        .userInfoUri(base + "/userinfo").issuerUri(base);
            }
            var registration = builder.build();
            http.oauth2Login(o -> o
                    .clientRegistrationRepository(new InMemoryClientRegistrationRepository(registration))
                    .userInfoEndpoint(u -> u.oidcUserService(new AllowedOidcUserService(store)))
                    .successHandler((req, res, a) -> res.sendRedirect(web.separate() ? web.origin() : props.webSuccessUrl()))
                    .failureHandler((req, res, ex) -> writeProblem(res, 403, "ACCOUNT_NOT_ALLOWED", "Forbidden",
                            "This Google account may not sign in")));
        } else {
            log.info("event=google_web_login_off reason=HISHAAB_GOOGLE_WEB_CLIENT_ID_not_set");
        }
        return http.build();
    }

    /** Exactly one web origin, with its session cookie. Phones and scripts send no Origin and are not affected. */
    static CorsConfigurationSource cors(WebProperties web) {
        CorsConfiguration c = new CorsConfiguration();
        c.setAllowedOrigins(List.of(web.origin()));
        c.setAllowCredentials(true);
        c.setAllowedMethods(List.of("GET", "HEAD", "POST", "PATCH", "DELETE"));
        c.setAllowedHeaders(List.of("Content-Type", "X-XSRF-TOKEN"));
        c.setExposedHeaders(List.of("Retry-After"));
        c.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", c);
        return source;
    }

    /** The web app must be able to read XSRF-TOKEN, so the cookie is set on its (parent) domain. */
    static CookieCsrfTokenRepository csrfCookies(WebProperties web) {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieCustomizer(c -> {
            c.sameSite("Lax");
            if (web.separate() && !"localhost".equals(web.host())) {
                c.domain(web.host());
            }
        });
        return repository;
    }

    private static AuthorizationManager<RequestAuthorizationContext> you(String scope) {
        return AuthorizationManagers.allOf(AuthorityAuthorizationManager.hasRole(Roles.USER),
                AuthorityAuthorizationManager.hasAuthority("SCOPE_" + scope));
    }

    @Bean
    UserDetailsService users(BasicAuthProperties basic, PasswordEncoder encoder) {
        if (!basic.enabled()) {
            return new InMemoryUserDetailsManager(); // no password login
        }
        if (!StringUtils.hasText(basic.username()) || !StringUtils.hasText(basic.password())) {
            throw new IllegalStateException(
                    "password login is enabled but HISHAAB_LOGIN_USER / HISHAAB_LOGIN_PASSWORD are not set");
        }
        return new InMemoryUserDetailsManager(User.withUsername(basic.username())
                .password(encoder.encode(basic.password()))
                .authorities("ROLE_" + Roles.USER, "SCOPE_read", "SCOPE_write", "SCOPE_admin")
                .build());
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    static void writeProblem(HttpServletResponse res, int status, String code, String title, String detail)
            throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        res.getWriter().write("{\"type\":\"https://hishaab/errors/" + code.toLowerCase(java.util.Locale.ROOT).replace('_', '-')
                + "\",\"title\":\"" + title + "\",\"status\":" + status
                + ",\"detail\":\"" + detail + "\",\"code\":\"" + code + "\"}");
    }

    /** Browser sessions get the CSRF token as the {@code XSRF-TOKEN} cookie (sent back as {@code X-XSRF-TOKEN}). */
    static final class CsrfCookieFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (request.getSession(false) != null && request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken t) {
                t.getToken(); // loads the deferred token so the cookie is written
            }
            chain.doFilter(request, response);
        }
    }
}
