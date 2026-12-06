package org.example.oms.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/** SPEC-0097: a refused request gets 401, WWW-Authenticate: Bearer and an RFC 7807 problem; it is counted. */
class ProblemAuthenticationEntryPointTest {

    private static final String TOKEN = "eyJhbGciOiJSUzI1NiJ9.secret-payload.sig";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final JsonMapper json = JsonMapper.builder().build();
    private final ProblemAuthenticationEntryPoint entryPoint = new ProblemAuthenticationEntryPoint(json, registry);

    private MockHttpServletResponse commence(AuthenticationException exception) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/command/execute");
        request.addHeader("Authorization", "Bearer " + TOKEN);
        MockHttpServletResponse response = new MockHttpServletResponse();
        entryPoint.commence(request, response, exception);
        return response;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> body(MockHttpServletResponse response) throws Exception {
        return json.readValue(response.getContentAsString(), Map.class);
    }

    private double count(String reason) {
        return registry.get(ProblemAuthenticationEntryPoint.METRIC).tag("reason", reason).counter().count();
    }

    @Test
    void missingToken() throws Exception {
        MockHttpServletResponse response = commence(new InsufficientAuthenticationException("Full authentication is required"));
        assertEquals(401, response.getStatus());
        assertTrue(response.getHeader("WWW-Authenticate").startsWith("Bearer"));
        assertEquals("application/problem+json", response.getContentType());
        Map<String, Object> problem = body(response);
        assertEquals("urn:oms:error:unauthorized", problem.get("type"));
        assertEquals("Unauthorized", problem.get("title"));
        assertEquals(401, problem.get("status"));
        assertEquals("A valid bearer token is required", problem.get("detail"));
        assertEquals(1.0, count("missing"));
    }

    @Test
    void invalidToken() throws Exception {
        MockHttpServletResponse response = commence(new InvalidBearerTokenException("Jwt expired at ..."));
        assertEquals(401, response.getStatus());
        assertTrue(response.getHeader("WWW-Authenticate").contains("error=\"invalid_token\""));
        assertEquals("The bearer token is not valid", body(response).get("detail"));
        assertFalse(response.getContentAsString().contains(TOKEN), "the token is never echoed");
        assertEquals(1.0, count("invalid"));
    }

    @Test
    void keysUnavailable() throws Exception {
        MockHttpServletResponse response = commence(new AuthenticationServiceException("Couldn't retrieve remote JWK set"));
        assertEquals(401, response.getStatus());
        assertTrue(response.getHeader("WWW-Authenticate").startsWith("Bearer"));
        assertEquals("The token's signing keys could not be fetched", body(response).get("detail"));
        assertEquals(1.0, count("unavailable"));
        assertEquals(0.0, count("invalid"));
    }
}
