package org.omslab.core.config;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.List;

import org.omslab.core.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.Cookie;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0097 AC-1 and AC-9, without a database or Kafka: the real {@link SecurityConfig} filter chain
 * in a minimal web context with stub controllers. The JWKS URI points at a closed port, as an
 * identity provider that was never reachable.
 */
@SpringJUnitWebConfig(SecurityConfigWebTest.Context.class)
class SecurityConfigWebTest {

    private static final TestJwtIssuer ISSUER = TestJwtIssuer.start();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestJwtIssuer.ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> "http://127.0.0.1:" + closedPort() + "/jwks");
        registry.add("spring.security.oauth2.resourceserver.jwt.audiences", () -> TestJwtIssuer.AUDIENCE);
    }

    /**
     * Deliberately not a {@code @Configuration} and with no {@code @Controller}: oms-core's component
     * scan covers this package on the test classpath, and must not pick up these stubs.
     */
    @EnableWebMvc
    @Import({SecurityConfig.class, WebConfig.class, OmsJwtAuthenticationConverter.class,
        ProblemAuthenticationEntryPoint.class, org.omslab.core.security.TokenRolesConverter.class,
        org.omslab.core.security.ForbiddenAccessHandler.class})
    static class Context {
        @Bean
        RouterFunction<ServerResponse> stubs() {
            return RouterFunctions.route()
                    .POST("/api/command/execute", request -> ServerResponse.ok().body("executed"))
                    .GET("/api/query/search", request -> ServerResponse.ok().body("ok"))
                    .GET("/api/query/admin/outbox/summary", request -> ServerResponse.ok().body("ok"))
                    .GET("/api/v1/metamodel", request -> ServerResponse.ok().body("ok"))
                    .GET("/actuator/health", request -> ServerResponse.ok().body("ok"))
                    .GET("/v3/api-docs", request -> ServerResponse.ok().body("ok"))
                    .GET("/v3/api-docs.yaml", request -> ServerResponse.ok().body("ok"))
                    .GET("/swagger-ui/index.html", request -> ServerResponse.ok().body("ok"))
                    .build();
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private MeterRegistry meterRegistry;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void apiPathsNeedAuthenticationAndOpenPathsDoNot() throws Exception {
        mockMvc.perform(post("/api/command/execute").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", startsWith("Bearer")))
                .andExpect(jsonPath("$.type").value("urn:oms:error:unauthorized"));
        for (String path : new String[] {"/api/query/search", "/api/query/admin/outbox/summary", "/api/v1/metamodel", "/api/x"}) {
            mockMvc.perform(get(path)).andExpect(status().isUnauthorized())
                    .andExpect(header().string("WWW-Authenticate", startsWith("Bearer")));
        }
        for (String path : new String[] {"/actuator/health", "/v3/api-docs", "/v3/api-docs.yaml", "/swagger-ui/index.html"}) {
            mockMvc.perform(get(path)).andExpect(status().isOk());
        }
        // A browser's CORS preflight carries no token and must pass.
        mockMvc.perform(options("/api/command/execute")
                        .header("Origin", "http://localhost:8080")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization,content-type"))
                .andExpect(status().is(not(401)))
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8080"));
    }

    @Test
    void unreachableKeysAnswer401Not500() throws Exception {
        double before = unavailable();
        mockMvc.perform(post("/api/command/execute").contentType("application/json").content("{}")
                        .header("Authorization", ISSUER.bearer("trader-1")))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", startsWith("Bearer")))
                .andExpect(jsonPath("$.type").value("urn:oms:error:unauthorized"))
                .andExpect(jsonPath("$.detail").value("The token's signing keys could not be fetched"));
        assertEquals(before + 1, unavailable());
    }

    @Test
    void anInvalidTokenIs401InvalidToken() throws Exception {
        mockMvc.perform(get("/api/query/search").header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", startsWith("Bearer error=\"invalid_token\"")))
                .andExpect(jsonPath("$.detail").value("The bearer token is not valid"));
    }

    /** SPEC-0195 AC-7: why the API needs no CSRF protection. What a browser sends by itself is no login. */
    @Test
    void aCookieIsNoLogin() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/command/execute").contentType("application/json").content("{}")
                        .cookie(new Cookie("JSESSIONID", "0123456789ABCDEF")))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andReturn();
        assertNull(result.getRequest().getSession(false), "no session is created");

        // Nor does a session that holds a login, or basic credentials a browser has remembered.
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated("trader-1", null, List.of())));
        mockMvc.perform(post("/api/command/execute").contentType("application/json").content("{}").session(session))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/command/execute").contentType("application/json").content("{}")
                        .header("Authorization", "Basic dHJhZGVyLTE6eA=="))
                .andExpect(status().isUnauthorized());
    }

    private double unavailable() {
        return meterRegistry.get(ProblemAuthenticationEntryPoint.METRIC).tag("reason", "unavailable").counter().count();
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
