package org.example.oms.config;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers a request without a valid bearer token (SPEC-0097): Spring's
 * {@link BearerTokenAuthenticationEntryPoint} sets the status (401) and {@code WWW-Authenticate:
 * Bearer}; this adds an RFC 7807 body of type {@code urn:oms:error:unauthorized} (P-13), counts
 * {@code oms.api.authentication.failures{reason}} and logs the path and reason. The token itself is
 * never echoed or logged.
 */
@Slf4j
@Component
public class ProblemAuthenticationEntryPoint implements AuthenticationEntryPoint {

    static final String TYPE = "urn:oms:error:unauthorized";
    static final String METRIC = "oms.api.authentication.failures";

    /** Why a request was refused, the metric tag and the problem's detail. */
    enum Reason {
        MISSING("A valid bearer token is required"),
        INVALID("The bearer token is not valid"),
        UNAVAILABLE("The token's signing keys could not be fetched");

        final String detail;

        Reason(String detail) {
            this.detail = detail;
        }

        String tag() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private final BearerTokenAuthenticationEntryPoint bearer = new BearerTokenAuthenticationEntryPoint();
    private final JsonMapper jsonMapper;
    private final Map<Reason, Counter> failures = new java.util.EnumMap<>(Reason.class);

    public ProblemAuthenticationEntryPoint(JsonMapper jsonMapper, MeterRegistry meterRegistry) {
        this.jsonMapper = jsonMapper;
        for (Reason reason : Reason.values()) {
            failures.put(reason, Counter.builder(METRIC)
                    .description("API requests refused for want of a valid bearer token (SPEC-0097)")
                    .tag("reason", reason.tag())
                    .register(meterRegistry));
        }
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        Reason reason = reasonOf(exception);
        bearer.commence(request, response, exception);
        failures.get(reason).increment();
        if (reason == Reason.UNAVAILABLE) {
            log.warn("Refused {} {}: the identity provider's signing keys could not be fetched ({})",
                    request.getMethod(), request.getRequestURI(), exception.getMessage());
        } else {
            log.debug("Refused {} {}: {} bearer token", request.getMethod(), request.getRequestURI(), reason.tag());
        }
        Map<String, Object> problem = new LinkedHashMap<>();
        problem.put("type", TYPE);
        problem.put("title", "Unauthorized");
        problem.put("status", response.getStatus());
        problem.put("detail", reason.detail);
        problem.put("instance", request.getRequestURI());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getOutputStream().write(jsonMapper.writeValueAsBytes(problem));
    }

    static Reason reasonOf(AuthenticationException exception) {
        if (exception instanceof AuthenticationServiceException) {
            return Reason.UNAVAILABLE;
        }
        if (exception instanceof OAuth2AuthenticationException) {
            return Reason.INVALID;
        }
        return Reason.MISSING;
    }
}
