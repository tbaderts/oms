package org.example.oms.config;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Names the caller of a validated token (SPEC-0097): the configured principal claim
 * ({@code preferred_username} by default) when present, else {@code sub}. A token with neither is
 * refused. No authorities yet: roles come with SPEC-0098.
 */
@Component
public class OmsJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final String principalClaim;

    public OmsJwtAuthenticationConverter(
            @Value("${spring.security.oauth2.resourceserver.jwt.principal-claim-name:preferred_username}") String principalClaim) {
        this.principalClaim = principalClaim;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        String name = nonBlank(principalClaim == null || principalClaim.isBlank() ? null : jwt.getClaimAsString(principalClaim));
        if (name == null) {
            name = nonBlank(jwt.getSubject());
        }
        if (name == null) {
            throw new InvalidBearerTokenException("The token names no caller (no " + principalClaim + " or sub claim)");
        }
        return new JwtAuthenticationToken(jwt, List.of(), name);
    }

    private static String nonBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
