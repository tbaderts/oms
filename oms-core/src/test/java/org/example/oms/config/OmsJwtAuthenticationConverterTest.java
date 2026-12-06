package org.example.oms.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

/** SPEC-0097: the caller is the configured claim, else {@code sub}; a token with neither is refused. */
class OmsJwtAuthenticationConverterTest {

    private final OmsJwtAuthenticationConverter converter = new OmsJwtAuthenticationConverter("preferred_username", new org.example.oms.security.TokenRolesConverter("realm_access.roles"));

    private static Jwt jwt(Map<String, Object> claims) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "RS256")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).claim("iss", "https://issuer");
        claims.forEach(builder::claim);
        return builder.build();
    }

    @Test
    void nameIsPreferredUsernameElseSub() {
        AbstractAuthenticationToken both = converter.convert(jwt(Map.of("preferred_username", "trader-1", "sub", "f3a1")));
        assertEquals("trader-1", both.getName());
        assertTrue(both.getAuthorities().isEmpty(), "a token without a roles claim holds no role (SPEC-0098)");

        assertEquals("f3a1", converter.convert(jwt(Map.of("sub", "f3a1"))).getName());
        assertEquals("f3a1", converter.convert(jwt(Map.of("preferred_username", " ", "sub", "f3a1"))).getName());
        assertEquals("svc", new OmsJwtAuthenticationConverter("client_id", new org.example.oms.security.TokenRolesConverter("realm_access.roles"))
                .convert(jwt(Map.of("client_id", "svc", "sub", "x"))).getName());
    }

    @Test
    void tokenWithoutAnyPrincipalClaimIsRefused() {
        assertThrows(InvalidBearerTokenException.class, () -> converter.convert(jwt(Map.of("scope", "openid"))));
    }

    @Test
    void aNameLongerThanThePrincipalColumnIsRefused() {
        // order_events.principal and command_log.principal are varchar(255): a 401, not a failed insert.
        assertEquals(255, converter.convert(jwt(Map.of("sub", "x".repeat(255)))).getName().length());
        assertThrows(InvalidBearerTokenException.class, () -> converter.convert(jwt(Map.of("sub", "x".repeat(256)))));
    }
}
