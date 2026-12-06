package org.example.oms.security;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * The caller's roles from its validated token (SPEC-0098): the string list at the dotted claim path
 * {@code oms.security.roles-claim} (Keycloak's realm roles, {@code realm_access.roles}, by default),
 * each as the authority {@code ROLE_<role>}. Every role is mapped; only the {@link OmsRole}s are ever
 * required.
 *
 * <p>A missing claim, a missing intermediate object or a value that is not a list gives no
 * authorities, never an exception: such a token is authenticated, holds no role, and is refused
 * whatever needs one.
 */
@Component
public class TokenRolesConverter implements Converter<Jwt, Collection<GrantedAuthority>> {

    static final String ROLE_PREFIX = "ROLE_";

    private final List<String> path;

    public TokenRolesConverter(@Value("${oms.security.roles-claim:realm_access.roles}") String rolesClaim) {
        this.path = rolesClaim == null || rolesClaim.isBlank() ? List.of() : List.of(rolesClaim.trim().split("\\."));
    }

    @Override
    public Collection<GrantedAuthority> convert(Jwt jwt) {
        if (path.isEmpty()) {
            return List.of();
        }
        Object value = jwt.getClaims().get(path.get(0));
        for (String segment : path.subList(1, path.size())) {
            if (!(value instanceof Map<?, ?> object)) {
                return List.of();
            }
            value = object.get(segment);
        }
        if (!(value instanceof Collection<?> roles)) {
            return List.of();
        }
        Set<GrantedAuthority> authorities = new LinkedHashSet<>();
        for (Object role : roles) {
            if (role instanceof String name && !name.isBlank()) {
                authorities.add(new SimpleGrantedAuthority(ROLE_PREFIX + name));
            }
        }
        return List.copyOf(authorities);
    }
}
