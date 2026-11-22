package in.moonman.hishaab.auth.internal;

/** Role names (without the {@code ROLE_} prefix). */
final class Roles {

    /** You, the owner (any sign-in method; API tokens are limited further by scopes). */
    static final String USER = "USER";

    /** A registered phone using an {@code hdt_} token (R-010-2). */
    static final String DEVICE = "DEVICE";

    private Roles() {
    }
}
