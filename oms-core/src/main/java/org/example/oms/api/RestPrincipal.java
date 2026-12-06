package org.example.oms.api;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The authenticated caller of the current REST request (SPEC-0097): the name the validated bearer
 * token gave it ({@code preferred_username}, else {@code sub}). Only the verified authentication is
 * read, never the request body or a header, so the principal cannot be spoofed.
 *
 * <p>{@code null} without a token authentication. In a running instance {@code /api/**} cannot
 * reach a controller unauthenticated (SecurityConfig); only tests that bypass the filter chain get
 * here without one (design D4).
 */
public final class RestPrincipal {

    private RestPrincipal() {}

    public static String current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication instanceof JwtAuthenticationToken ? authentication.getName() : null;
    }
}
