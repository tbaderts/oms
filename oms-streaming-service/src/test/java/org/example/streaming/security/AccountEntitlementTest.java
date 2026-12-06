package org.example.streaming.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * SPEC-0105: the subscriber's accounts from the {@code oms_accounts} claim. The same case table is in
 * oms-core's {@code AccountEntitlementResolverTest} (design D3); change both together.
 */
class AccountEntitlementTest {

    private static final Object ABSENT = new Object();

    static Stream<Arguments> claimCases() {
        return Stream.of(
                Arguments.of("list claim", List.of("A1", "A2"), AccountEntitlement.of(Set.of("A1", "A2"))),
                Arguments.of("single string claim", "A1", AccountEntitlement.of(Set.of("A1"))),
                Arguments.of("star alone gives all", List.of("*"), AccountEntitlement.ALL),
                Arguments.of("star anywhere gives all", List.of("A1", "*"), AccountEntitlement.ALL),
                Arguments.of("star as a string gives all", "*", AccountEntitlement.ALL),
                Arguments.of("missing claim gives none", ABSENT, AccountEntitlement.NONE),
                Arguments.of("empty list gives none", List.of(), AccountEntitlement.NONE),
                Arguments.of("blank string gives none", "  ", AccountEntitlement.NONE),
                Arguments.of("values trimmed, blanks dropped", List.of(" A1 ", "", "  "), AccountEntitlement.of(Set.of("A1"))),
                Arguments.of("non-string values ignored", List.of("A1", 7), AccountEntitlement.of(Set.of("A1"))),
                Arguments.of("claim of another type gives none", 42, AccountEntitlement.NONE));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void claimCases(String name, Object claim, AccountEntitlement expected) {
        assertEquals(expected, AccountEntitlement.from(jwt("oms_accounts", claim), "oms_accounts"));
    }

    @Test
    void claimNameIsConfigurable() {
        Jwt jwt = jwt("entitled_accounts", List.of("A9"));
        assertEquals(AccountEntitlement.of(Set.of("A9")), AccountEntitlement.from(jwt, "entitled_accounts"));
        assertEquals(AccountEntitlement.NONE, AccountEntitlement.from(jwt, "oms_accounts"));
    }

    @Test
    void noTokenGivesNone() {
        assertEquals(AccountEntitlement.NONE, AccountEntitlement.from(null, "oms_accounts"));
    }

    @Test
    void permitsFollowsTheEntitlement() {
        assertTrue(AccountEntitlement.ALL.permits("A1"));
        assertTrue(AccountEntitlement.ALL.permits(null), "all-accounts subscribers get records without an account");
        assertFalse(AccountEntitlement.NONE.permits("A1"));
        AccountEntitlement a1 = AccountEntitlement.of(Set.of("A1"));
        assertTrue(a1.permits("A1"));
        assertFalse(a1.permits("A2"));
        assertFalse(a1.permits(null), "a record without an account goes to all-accounts subscribers only");
    }

    private static Jwt jwt(String claim, Object value) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "RS256").subject("reader")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
        if (value != ABSENT) {
            builder.claim(claim, value);
        }
        return builder.build();
    }
}
