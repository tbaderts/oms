package org.example.oms.testsupport;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import org.example.oms.security.OmsRole;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.test.context.support.WithSecurityContextFactory;

/**
 * The ambient caller of integration tests whose MockMvc has no security chain: holds all four OMS
 * roles (SPEC-0098) and is entitled to every account (SPEC-0105, {@code oms_accounts: ["*"]}). It is
 * not a token authentication ({@code JwtAuthenticationToken}), so commands record no principal; the
 * claims sit on a {@link Jwt} principal, where the entitlement resolver reads them.
 */
public final class EveryRoleCaller implements WithSecurityContextFactory<WithEveryOmsRole> {

    public static final String NAME = "it-every-role";

    /** A new authenticated caller holding every OMS role and every account. */
    public static TestingAuthenticationToken authentication() {
        Jwt jwt = Jwt.withTokenValue("it-every-role")
                .header("alg", "none")
                .subject(NAME)
                .claim("preferred_username", NAME)
                .claim(TestJwtIssuer.ACCOUNTS_CLAIM, List.of("*"))
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();
        TestingAuthenticationToken caller = new TestingAuthenticationToken(jwt, "n/a",
                Arrays.stream(OmsRole.values()).map(OmsRole::authority).toArray(String[]::new)) {
            @Override
            public String getName() {
                return NAME;
            }
        };
        caller.setAuthenticated(true);
        return caller;
    }

    @Override
    public SecurityContext createSecurityContext(WithEveryOmsRole annotation) {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication());
        return context;
    }
}
