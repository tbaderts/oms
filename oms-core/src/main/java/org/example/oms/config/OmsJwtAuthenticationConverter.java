package org.example.oms.config;

import org.example.oms.security.TokenRolesConverter;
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
 * refused. Its authorities are the token's roles, as {@code ROLE_<role>} ({@link TokenRolesConverter},
 * SPEC-0098).
 */
@Component
public class OmsJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    /** The width of order_events.principal and command_log.principal. */
    static final int MAX_PRINCIPAL_LENGTH = 255;

    private final String principalClaim;
    private final TokenRolesConverter rolesConverter;

    public OmsJwtAuthenticationConverter(
            @Value("${spring.security.oauth2.resourceserver.jwt.principal-claim-name:preferred_username}") String principalClaim,
            TokenRolesConverter rolesConverter) {
        this.principalClaim = principalClaim;
        this.rolesConverter = rolesConverter;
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
        if (name.length() > MAX_PRINCIPAL_LENGTH) {
            // It would not fit order_events.principal or command_log.principal.
            throw new InvalidBearerTokenException("The token's caller name is longer than " + MAX_PRINCIPAL_LENGTH + " characters");
        }
        return new JwtAuthenticationToken(jwt, rolesConverter.convert(jwt), name);
    }

    private static String nonBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
