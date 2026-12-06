package org.example.oms.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.example.oms.config.OmsJwtAuthenticationConverter;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** SPEC-0098 AC-4: the caller's roles come from a configurable claim of the token, as {@code ROLE_<role>}. */
class TokenRolesConverterTest {

    private static Jwt jwt(Map<String, Object> claims) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "RS256")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60))
                .claim("iss", "https://issuer").claim("sub", "u-1");
        claims.forEach(builder::claim);
        return builder.build();
    }

    private static Set<String> names(java.util.Collection<? extends GrantedAuthority> authorities) {
        return authorities.stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }

    @Test
    void readsRealmRoles() {
        TokenRolesConverter converter = new TokenRolesConverter("realm_access.roles");
        Jwt token = jwt(Map.of("realm_access", Map.of("roles", List.of("oms-client", "oms-trader", "offline_access"))));
        assertEquals(Set.of("ROLE_oms-client", "ROLE_oms-trader", "ROLE_offline_access"), names(converter.convert(token)));
        assertEquals("ROLE_oms-ops", OmsRole.OPS.authority());
        assertEquals("oms-venue", OmsRole.VENUE.roleName());
    }

    @Test
    void configurableClaimPath() {
        assertEquals(Set.of("ROLE_oms-venue"),
                names(new TokenRolesConverter("roles").convert(jwt(Map.of("roles", List.of("oms-venue"))))));
        assertEquals(Set.of("ROLE_oms-ops"), names(new TokenRolesConverter("resource_access.oms-core.roles")
                .convert(jwt(Map.of("resource_access", Map.of("oms-core", Map.of("roles", List.of("oms-ops"))))))));
    }

    @Test
    void missingOrMalformedClaimGivesNoRoles() {
        TokenRolesConverter converter = new TokenRolesConverter("realm_access.roles");
        assertTrue(converter.convert(jwt(Map.of())).isEmpty(), "no claim");
        assertTrue(converter.convert(jwt(Map.of("realm_access", "oms-ops"))).isEmpty(), "intermediate not an object");
        assertTrue(converter.convert(jwt(Map.of("realm_access", Map.of()))).isEmpty(), "no roles in the object");
        assertTrue(converter.convert(jwt(Map.of("realm_access", Map.of("roles", "oms-ops")))).isEmpty(), "not a list");
        assertEquals(Set.of("ROLE_oms-ops"), names(converter.convert(
                jwt(Map.of("realm_access", Map.of("roles", List.of("oms-ops", 7, " ")))))), "non-strings and blanks ignored");
        assertTrue(new TokenRolesConverter("").convert(jwt(Map.of("realm_access", Map.of("roles", List.of("oms-ops"))))).isEmpty(),
                "blank claim path");
    }

    /** T-4: the authentication of a validated token carries the role authorities; its name is unchanged. */
    @Test
    void authenticationCarriesRoleAuthorities() {
        OmsJwtAuthenticationConverter authentication =
                new OmsJwtAuthenticationConverter("preferred_username", new TokenRolesConverter("realm_access.roles"));
        var token = authentication.convert(jwt(Map.of("preferred_username", "trader-1",
                "realm_access", Map.of("roles", List.of("oms-client", "oms-trader")))));
        assertEquals("trader-1", token.getName());
        assertEquals(Set.of("ROLE_oms-client", "ROLE_oms-trader"), names(token.getAuthorities()));
    }
}
