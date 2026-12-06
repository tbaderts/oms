package org.example.streaming.security;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.security.oauth2.jwt.Jwt;

/**
 * The accounts a stream subscriber may see (SPEC-0105): all of them, or a fixed set; an empty set
 * means nothing (deny by default). Read from the validated token's {@code oms_accounts} claim with the
 * same rules as oms-core's {@code AccountEntitlementResolver} (design D3: a deliberate small copy,
 * kept in step by identical test case tables):
 * <ul>
 *   <li>a list of account ids, or a single string;
 *   <li>values trimmed and blanks dropped; {@value #ALL_ACCOUNTS} anywhere means every account;
 *   <li>no claim or an empty one: nothing.
 * </ul>
 * A record without an account reaches all-accounts subscribers only.
 */
public record AccountEntitlement(boolean all, Set<String> accounts) {

    public static final String ALL_ACCOUNTS = "*";
    public static final AccountEntitlement ALL = new AccountEntitlement(true, Set.of());
    public static final AccountEntitlement NONE = new AccountEntitlement(false, Set.of());

    public AccountEntitlement {
        accounts = all ? Set.of() : Set.copyOf(accounts);
    }

    /** Exactly these accounts; {@link #NONE} when there are none. */
    public static AccountEntitlement of(Set<String> accounts) {
        return accounts.isEmpty() ? NONE : new AccountEntitlement(false, accounts);
    }

    /** The entitlement in this token's {@code claim}; {@link #NONE} without a token. */
    public static AccountEntitlement from(Jwt jwt, String claim) {
        if (jwt == null) {
            return NONE;
        }
        Object value = jwt.getClaims().get(claim);
        Collection<?> values;
        if (value instanceof String single) {
            values = List.of(single);
        } else if (value instanceof Collection<?> many) {
            values = many;
        } else {
            return NONE;
        }
        Set<String> accounts = new LinkedHashSet<>();
        for (Object element : values) {
            if (element instanceof String account && !account.isBlank()) {
                String trimmed = account.trim();
                if (ALL_ACCOUNTS.equals(trimmed)) {
                    return ALL;
                }
                accounts.add(trimmed);
            }
        }
        return of(accounts);
    }

    public boolean permits(String account) {
        return all || (account != null && accounts.contains(account));
    }

    /** How many accounts, for logs: -1 for all. */
    public int size() {
        return all ? -1 : accounts.size();
    }
}
