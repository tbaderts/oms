package org.example.oms.security;

import java.io.IOException;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

/**
 * Answers an authenticated request the filter chain refused for a missing role (SPEC-0098): an
 * Admin operation or a non-health actuator endpoint without {@code oms-ops}. It writes one WARN line
 * (principal, method, path, the roles held) and hands the refusal to Spring MVC's exception
 * resolvers, so that {@code GlobalExceptionHandler} writes the same {@code urn:oms:error:forbidden}
 * problem as for a refused command. A request without a token never gets here: it is a 401.
 */
@Slf4j
@Component
public class ForbiddenAccessHandler implements AccessDeniedHandler {

    private final HandlerExceptionResolver resolver;

    public ForbiddenAccessHandler(@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException refused)
            throws IOException {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        log.warn("Request refused for missing role: principal={} method={} path={} roles={}",
                caller != null ? caller.getName() : null, request.getMethod(), request.getRequestURI(),
                CommandAuthorizer.roleNames(caller));
        if (resolver.resolveException(request, response, null, refused) == null) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
        }
    }
}
