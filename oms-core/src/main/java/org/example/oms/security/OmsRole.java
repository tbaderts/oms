package org.example.oms.security;

/**
 * The OMS roles a caller's token can hold (SPEC-0098), by their names in the identity provider's
 * realm. A caller may hold several; what each may send over the command API is declared on the
 * command's registry entry ({@code CommandType#roles()}).
 */
public enum OmsRole {

    /** Enters orders and asks to cancel or replace them. */
    CLIENT("oms-client"),
    /** Places market orders for a client order (SPEC-0022). */
    TRADER("oms-trader"),
    /** Answers for the venue: accept, reject, fill, cancel, cancel-reject, replace. */
    VENUE("oms-venue"),
    /** Operations: busts, whacks, corrections, expire, close, the Admin views and the actuator. */
    OPS("oms-ops");

    private final String roleName;

    OmsRole(String roleName) {
        this.roleName = roleName;
    }

    /** The role's name in the token, e.g. {@code oms-ops}. */
    public String roleName() {
        return roleName;
    }

    /** The Spring Security authority of the role, e.g. {@code ROLE_oms-ops}, so {@code hasRole("oms-ops")} matches it. */
    public String authority() {
        return TokenRolesConverter.ROLE_PREFIX + roleName;
    }
}
