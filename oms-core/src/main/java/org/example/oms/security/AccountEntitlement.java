package org.example.oms.security;

import java.util.Set;

/**
 * The accounts a reader may see (SPEC-0105): all of them, or a fixed set. An empty set means nothing
 * (deny by default). An order without an account is visible to all-accounts readers only.
 */
public record AccountEntitlement(boolean all, Set<String> accounts) {

    public static final AccountEntitlement ALL = new AccountEntitlement(true, Set.of());
    public static final AccountEntitlement NONE = new AccountEntitlement(false, Set.of());

    public AccountEntitlement {
        accounts = all ? Set.of() : Set.copyOf(accounts);
    }

    /** Exactly these accounts; {@link #NONE} when there are none. */
    public static AccountEntitlement of(Set<String> accounts) {
        return accounts.isEmpty() ? NONE : new AccountEntitlement(false, accounts);
    }

    public boolean permits(String account) {
        return all || (account != null && accounts.contains(account));
    }

    /** True when the reader sees nothing. */
    public boolean none() {
        return !all && accounts.isEmpty();
    }
}
