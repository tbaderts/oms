package org.example.oms.testsupport;

import java.util.List;
import java.util.concurrent.Callable;

import org.example.oms.security.OmsRole;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;

/**
 * A named caller with one role, for a test class whose MockMvc has no security chain
 * ({@link WithEveryOmsRole}): the authentication a validated token gives, without a token.
 */
public final class RestCaller {

    private RestCaller() {}

    /** Runs {@code request} as this caller, then puts the class's own caller back. */
    public static <T> T as(String name, OmsRole role, Callable<T> request) throws Exception {
        Authentication before = TestSecurityContextHolder.getContext().getAuthentication();
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").claim("preferred_username", name).subject(name).build();
        TestSecurityContextHolder.setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(role.authority())), name));
        try {
            return request.call();
        } finally {
            TestSecurityContextHolder.setAuthentication(before);
        }
    }
}
