package in.moonman.hishaab.auth.internal;

import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.AuditLog;
import in.moonman.hishaab.shared.Ids;
import java.sql.Array;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * SPEC-050 storage: the allowed user, rotating refresh tokens (R-050-4) and scoped API tokens (R-050-7).
 * Token values are never stored or logged; only their SHA-256 (H-6).
 */
@Service
class JdbcAuthStore {

    static final Set<String> SCOPES = Set.of("read", "write", "admin");
    private static final Logger log = LoggerFactory.getLogger(JdbcAuthStore.class);

    record TokenPair(String tokenType, String accessToken, Instant accessTokenExpiresAt, String refreshToken,
                     Instant refreshTokenExpiresAt) {
    }

    record ApiTokenView(UUID id, String name, List<String> scopes, Instant createdAt, Instant lastUsedAt,
                        Instant revokedAt) {
    }

    /** The token value is returned once, at creation. */
    record ApiTokenCreated(UUID id, String name, List<String> scopes, String token, Instant createdAt) {
    }

    record ApiTokenPrincipal(UUID tokenId, String name, Set<String> scopes) {
    }

    private final JdbcTemplate jdbc;
    private final AuthProperties props;
    private final AccessTokens access;
    private final AuditLog audit;
    private final Clock clock;

    JdbcAuthStore(JdbcTemplate jdbc, AuthProperties props, AccessTokens access, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.props = props;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    // ---- users (R-050-1) ------------------------------------------------------------------------------------

    /** The allowed person's row, created on first login. Anyone else → 403 and nothing stored. */
    @Transactional
    UUID loginUser(String email) {
        if (!props.isAllowed(email)) {
            log.warn("event=login_refused reason=email_not_allowed");
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_NOT_ALLOWED", "this account may not sign in");
        }
        String clean = email.strip().toLowerCase(java.util.Locale.ROOT);
        UUID id = jdbc.queryForList("SELECT id FROM app_user WHERE lower(email) = ?", UUID.class, clean).stream()
                .findFirst().orElseGet(() -> {
                    UUID created = Ids.newId();
                    jdbc.update("INSERT INTO app_user (id, email) VALUES (?, ?)", created, clean);
                    return created;
                });
        jdbc.update("UPDATE app_user SET last_login_at = now() WHERE id = ?", id);
        audit.record("user", "app_user", id.toString(), "LOGIN", null, null);
        return id;
    }

    // ---- refresh tokens (R-050-4) -----------------------------------------------------------------------------

    @Transactional
    TokenPair issuePair(UUID userId, UUID familyId) {
        String email = jdbc.queryForObject("SELECT email FROM app_user WHERE id = ?", String.class, userId);
        AccessTokens.Issued token = access.issue(userId, email);
        String refresh = SecretTokens.newToken(SecretTokens.REFRESH);
        Instant expires = clock.instant().plus(props.refreshTokenTtl());
        jdbc.update("INSERT INTO refresh_token (id, user_id, family_id, token_hash, expires_at) VALUES (?, ?, ?, ?, ?)",
                Ids.newId(), userId, familyId, SecretTokens.hash(refresh), utc(expires));
        return new TokenPair("Bearer", token.token(), token.expiresAt(), refresh, expires);
    }

    /**
     * Rotation: a valid refresh token is spent and a new pair issued in the same family. A token that was already
     * spent means someone holds a copy: the whole family is revoked (AC-050-3).
     */
    @Transactional(noRollbackFor = ApiException.class)
    TokenPair refresh(String refreshToken) {
        List<Map<String, Object>> rows = refreshToken == null ? List.of() : jdbc.queryForList("""
                SELECT id, user_id, family_id, expires_at, revoked_at FROM refresh_token WHERE token_hash = ?
                FOR UPDATE""", SecretTokens.hash(refreshToken));
        if (rows.isEmpty()) {
            throw unauthorized("INVALID_REFRESH_TOKEN", "refresh token is not valid");
        }
        Map<String, Object> row = rows.getFirst();
        UUID family = (UUID) row.get("family_id");
        if (row.get("revoked_at") != null) {
            int revoked = revokeFamily(family);
            log.warn("event=refresh_token_reuse familyRevoked={}", revoked);
            audit.record("system", "refresh_token", family.toString(), "FAMILY_REVOKED_ON_REUSE", null, null);
            throw unauthorized("REFRESH_TOKEN_REUSED", "this refresh token was already used; sign in again");
        }
        if (((java.sql.Timestamp) row.get("expires_at")).toInstant().isBefore(clock.instant())) {
            throw unauthorized("INVALID_REFRESH_TOKEN", "refresh token has expired");
        }
        TokenPair pair = issuePair((UUID) row.get("user_id"), family);
        UUID next = jdbc.queryForObject("SELECT id FROM refresh_token WHERE token_hash = ?", UUID.class,
                SecretTokens.hash(pair.refreshToken()));
        jdbc.update("UPDATE refresh_token SET revoked_at = now(), replaced_by = ? WHERE id = ?", next, row.get("id"));
        return pair;
    }

    /** Sign out on this phone: the token's whole family stops working. */
    @Transactional
    void logout(String refreshToken) {
        if (refreshToken == null) {
            return;
        }
        jdbc.queryForList("SELECT family_id FROM refresh_token WHERE token_hash = ?", UUID.class,
                SecretTokens.hash(refreshToken)).forEach(this::revokeFamily);
    }

    private int revokeFamily(UUID family) {
        return jdbc.update("UPDATE refresh_token SET revoked_at = now() WHERE family_id = ? AND revoked_at IS NULL",
                family);
    }

    // ---- API tokens (R-050-7) ---------------------------------------------------------------------------------

    @Transactional
    ApiTokenCreated createApiToken(String name, List<String> scopes) {
        if (name == null || name.isBlank() || name.strip().length() > 60) {
            throw invalid("name must be 1-60 characters");
        }
        Set<String> clean = new TreeSet<>(scopes == null ? List.of() : scopes);
        if (clean.isEmpty() || !SCOPES.containsAll(clean)) {
            throw invalid("scopes must be one or more of " + new TreeSet<>(SCOPES));
        }
        String token = SecretTokens.newToken(SecretTokens.API);
        UUID id = Ids.newId();
        jdbc.update("INSERT INTO api_token (id, name, token_hash, scopes) VALUES (?, ?, ?, ?)", ps -> {
            ps.setObject(1, id);
            ps.setString(2, name.strip());
            ps.setString(3, SecretTokens.hash(token));
            ps.setArray(4, ps.getConnection().createArrayOf("text", clean.toArray()));
        });
        audit.user("api_token", id, "CREATE", Map.of("name", name.strip(), "scopes", List.copyOf(clean)));
        Instant created = jdbc.queryForObject("SELECT created_at FROM api_token WHERE id = ?", OffsetDateTime.class, id)
                .toInstant();
        return new ApiTokenCreated(id, name.strip(), List.copyOf(clean), token, created);
    }

    @Transactional(readOnly = true)
    List<ApiTokenView> apiTokens() {
        return jdbc.query("SELECT * FROM api_token ORDER BY created_at, id", (rs, n) -> new ApiTokenView(
                rs.getObject("id", UUID.class), rs.getString("name"), scopes(rs.getArray("scopes")).stream().sorted().toList(),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), instant(rs.getObject("last_used_at", OffsetDateTime.class)),
                instant(rs.getObject("revoked_at", OffsetDateTime.class))));
    }

    @Transactional
    void revokeApiToken(UUID id) {
        if (jdbc.update("UPDATE api_token SET revoked_at = now() WHERE id = ? AND revoked_at IS NULL", id) == 0
                && jdbc.queryForList("SELECT id FROM api_token WHERE id = ?", UUID.class, id).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "API_TOKEN_NOT_FOUND", "api token " + id + " not found");
        }
        audit.user("api_token", id, "REVOKE", Map.of());
    }

    @Transactional
    Optional<ApiTokenPrincipal> authenticateApiToken(String token) {
        List<ApiTokenPrincipal> found = jdbc.query("""
                        UPDATE api_token SET last_used_at = now() WHERE token_hash = ? AND revoked_at IS NULL
                        RETURNING id, name, scopes""",
                (rs, n) -> new ApiTokenPrincipal(rs.getObject("id", UUID.class), rs.getString("name"),
                        scopes(rs.getArray("scopes"))), SecretTokens.hash(token));
        return found.stream().findFirst();
    }

    private static Set<String> scopes(Array array) throws java.sql.SQLException {
        return array == null ? Set.of() : Set.copyOf(Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList());
    }

    private static Instant instant(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }

    private static OffsetDateTime utc(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static ApiException unauthorized(String code, String detail) {
        return new ApiException(HttpStatus.UNAUTHORIZED, code, detail);
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail);
    }
}
