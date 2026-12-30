package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.List;
import java.util.Map;

import org.omslab.core.security.ForbiddenAccessHandler;
import org.omslab.core.security.OmsRole;
import org.omslab.core.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * SPEC-0098 AC-5 and AC-6, through the real filter chain with tokens from the local
 * {@link TestJwtIssuer}: the Admin operations and every actuator endpoint but health and info need
 * {@code oms-ops}, on the command instance and on the query service.
 */
class OperatorAccessIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    private static final TestJwtIssuer ISSUER = TestJwtIssuer.shared();
    private static final String CLIENT = ISSUER.bearer("client-1", OmsRole.CLIENT);
    private static final String VENUE = ISSUER.bearer("venue-1", OmsRole.VENUE);
    private static final String OPS = ISSUER.bearer("ops-1", OmsRole.OPS);

    private static ConfigurableApplicationContext query;

    @Autowired WebApplicationContext context;
    @Autowired Environment environment;

    private MockMvc secured;

    @BeforeEach
    void securedMockMvc() {
        noAmbientCaller();
        secured = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @AfterAll
    static void stopQueryInstance() {
        if (query != null) {
            query.close();
            query = null;
        }
    }

    /** AC-5 */
    @Test
    void adminOperationsNeedOps() throws Exception {
        for (String path : List.of("/api/query/admin/outbox/summary", "/api/query/admin/dead-letters")) {
            for (String bearer : List.of(CLIENT, VENUE)) {
                forbidden(answer(secured, get(path), bearer), path);
            }
            assertEquals(200, answer(secured, get(path), OPS).getStatus(), path);
        }
    }

    /** SPEC-0099: the redrive operations of the command API are operator operations too. */
    @Test
    void redriveNeedsOpsRole() throws Exception {
        for (String path : List.of("/api/command/admin/outbox/messages/999999999/redrive",
                "/api/command/admin/dead-letters/commands.oms-core.DLT/records/0/999999999/redrive")) {
            for (String bearer : List.of(CLIENT, VENUE)) {
                forbidden(answer(secured, post(path), bearer), path);
            }
            int ops = answer(secured, post(path), OPS).getStatus();
            assertTrue(ops != 401 && ops != 403, path + " reaches the controller for oms-ops, got " + ops);
        }
    }

    /** AC-5: one WARN line per refused request, with the principal, method, path and roles held. */
    @Test
    void refusedRequestWritesOneWarnLine() throws Exception {
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        Logger logger = (Logger) LoggerFactory.getLogger(ForbiddenAccessHandler.class);
        logger.addAppender(logs);
        try {
            forbidden(answer(secured, get("/api/query/admin/outbox/summary"), CLIENT), "admin");
        } finally {
            logger.detachAppender(logs);
        }
        assertEquals(1, logs.list.size());
        assertEquals(Level.WARN, logs.list.get(0).getLevel());
        assertEquals("Request refused for missing role: principal=client-1 method=GET path=/api/query/admin/outbox/summary"
                + " roles=[oms-client]", logs.list.get(0).getFormattedMessage());
    }

    /** AC-6: command instance, open endpoints. */
    @Test
    void healthAndInfoStayOpen() throws Exception {
        MockMvc unsecured = MockMvcBuilders.webAppContextSetup(context).build();
        for (String path : List.of("/actuator/health", "/actuator/health/leadership", "/actuator/info")) {
            assertAsToday(secured, unsecured, path);
        }
    }

    /** AC-6: command instance, operator endpoints. */
    @Test
    void metricsNeedOps() throws Exception {
        // SecurityConfig matches the actuator by path: moving it would let any caller through.
        assertEquals("/actuator", environment.getProperty("management.endpoints.web.base-path", "/actuator"),
                "SecurityConfig.OPERATOR_ACTUATOR_PATHS assume the actuator base path /actuator");
        assertEquals(null, environment.getProperty("management.server.port"),
                "SecurityConfig.OPERATOR_ACTUATOR_PATHS assume the actuator on the application port");
        operatorOnly(secured, "GET", "/actuator/metrics");
        operatorOnly(secured, "GET", "/actuator");
    }

    /** AC-6: the query service (profile query) applies the same rules. */
    @Test
    void queryServiceActuatorRules() throws Exception {
        WebApplicationContext queryContext = queryInstance();
        MockMvc querySecured = MockMvcBuilders.webAppContextSetup(queryContext).apply(springSecurity()).build();
        MockMvc queryUnsecured = MockMvcBuilders.webAppContextSetup(queryContext).build();
        for (String path : List.of("/actuator/health", "/actuator/health/replica", "/actuator/info")) {
            assertAsToday(querySecured, queryUnsecured, path);
        }
        operatorOnly(querySecured, "GET", "/actuator/metrics");
        // The Admin operations do not exist there (SPEC-0021): an operator gets 404, anyone else 403.
        forbidden(answer(querySecured, get("/api/query/admin/outbox/summary"), CLIENT), "query admin");
        assertEquals(404, answer(querySecured, get("/api/query/admin/outbox/summary"), OPS).getStatus());
    }

    /** SPEC-0191 AC-7: the fills are read through /executions/search, and there is nothing left to rebuild. */
    @Test
    void projectionEndpointsAreGone() throws Exception {
        assertEquals(200, answer(secured, get("/api/query/executions/search"), OPS).getStatus(), "the token suffices");
        assertEquals(404, answer(secured, get("/api/query/executions"), OPS).getStatus());
        assertEquals(404, answer(secured, post("/actuator/projections/order_execution/rebuild"), OPS).getStatus());
        MockMvc querySecured = MockMvcBuilders.webAppContextSetup(queryInstance()).apply(springSecurity()).build();
        assertEquals(404, answer(querySecured, get("/api/query/executions"), OPS).getStatus());
    }

    /** SPEC-0168 AC-1: neither instance serves the Prometheus endpoint, not even to an operator. */
    @Test
    void prometheusEndpointIsGone() throws Exception {
        assertEquals(404, answer(secured, get("/actuator/prometheus"), OPS).getStatus());
        MockMvc querySecured = MockMvcBuilders.webAppContextSetup(queryInstance()).apply(springSecurity()).build();
        assertEquals(404, answer(querySecured, get("/actuator/prometheus"), OPS).getStatus());
    }

    // --- helpers -------------------------------------------------------------------------------

    private WebApplicationContext queryInstance() {
        if (query == null) {
            query = QueryInstance.start(environment.getProperty("spring.datasource.url"),
                    environment.getProperty("spring.datasource.username"),
                    environment.getProperty("spring.datasource.password"), Map.of());
        }
        return (WebApplicationContext) query;
    }

    /** 401 without a token, 403 problem with a client token, success with an ops token. */
    private static void operatorOnly(MockMvc mockMvc, String method, String path) throws Exception {
        MockHttpServletResponse anonymous = mockMvc.perform(request(method, path)).andReturn().getResponse();
        assertEquals(401, anonymous.getStatus(), path);
        assertTrue(anonymous.getHeader("WWW-Authenticate").startsWith("Bearer"), path);
        forbidden(answer(mockMvc, request(method, path), CLIENT), path);
        MockHttpServletResponse ops = answer(mockMvc, request(method, path), OPS);
        assertEquals(200, ops.getStatus(), path + ": " + ops.getContentAsString());
    }

    /** Without a token, through the chain, the same status and body as with no chain at all. */
    private static void assertAsToday(MockMvc secured, MockMvc unsecured, String path) throws Exception {
        MockHttpServletResponse through = secured.perform(get(path)).andReturn().getResponse();
        MockHttpServletResponse direct = unsecured.perform(get(path)).andReturn().getResponse();
        assertEquals(direct.getStatus(), through.getStatus(), path);
        assertTrue(through.getStatus() == 200 || through.getStatus() == 503, path + ": " + through.getStatus());
        assertEquals(direct.getContentType(), through.getContentType(), path);
    }

    private static MockHttpServletRequestBuilder request(String method, String path) {
        return "POST".equals(method) ? post(path) : get(path);
    }

    private static MockHttpServletResponse answer(MockMvc mockMvc, MockHttpServletRequestBuilder request, String bearer)
            throws Exception {
        RequestBuilder withToken = request.header("Authorization", bearer);
        return mockMvc.perform(withToken).andReturn().getResponse();
    }

    private static void forbidden(MockHttpServletResponse response, String what) throws Exception {
        String body = response.getContentAsString();
        assertEquals(403, response.getStatus(), what + ": " + body);
        assertEquals("urn:oms:error:forbidden", JsonPath.read(body, "$.type"), what);
        assertEquals("Forbidden", JsonPath.read(body, "$.title"), what);
    }
}
