package org.example.oms.security;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * The current reader's {@link AccountEntitlement} (SPEC-0105), from the validated token's
 * {@code oms.security.entitlements.accounts-claim} ({@code oms_accounts} by default):
 * <ul>
 *   <li>a list of account ids, or a single string (Keycloak's single- and multi-valued attributes);
 *   <li>values are trimmed and blanks dropped; {@value #ALL_ACCOUNTS} anywhere means every account;
 *   <li>no claim, an empty one, or no token at all: nothing (deny by default).
 * </ul>
 * Only the verified authentication is read, never the request, so the entitlement cannot be spoofed.
 * Replacing the source (an OMS-owned entitlement store) replaces only this class.
 *
 * <p>The claims are read from the authentication's {@link Jwt} principal, which a
 * {@code JwtAuthenticationToken} always has.
 */
@Slf4j
@Component
public class AccountEntitlementResolver {

    public static final String ALL_ACCOUNTS = "*";

    private final String claim;

    public AccountEntitlementResolver(@Value("${oms.security.entitlements.accounts-claim:oms_accounts}") String claim) {
        this.claim = claim;
    }

    public AccountEntitlement current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof Jwt jwt)) {
            log.debug("Entitlement: no token authentication, no accounts");
            return AccountEntitlement.NONE;
        }
        AccountEntitlement entitlement = fromClaim(jwt.getClaims().get(claim));
        log.debug("Entitlement: principal={} all={} accounts={}",
                authentication.getName(), entitlement.all(), entitlement.accounts().size());
        return entitlement;
    }

    static AccountEntitlement fromClaim(Object value) {
        Collection<?> values;
        if (value instanceof String single) {
            values = List.of(single);
        } else if (value instanceof Collection<?> many) {
            values = many;
        } else {
            return AccountEntitlement.NONE;
        }
        Set<String> accounts = new LinkedHashSet<>();
        for (Object element : values) {
            if (element instanceof String account && !account.isBlank()) {
                String trimmed = account.trim();
                if (ALL_ACCOUNTS.equals(trimmed)) {
                    return AccountEntitlement.ALL;
                }
                accounts.add(trimmed);
            }
        }
        return AccountEntitlement.of(accounts);
    }
}
