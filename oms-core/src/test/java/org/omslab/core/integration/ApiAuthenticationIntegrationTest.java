package org.omslab.core.integration;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import org.omslab.core.security.OmsRole;
import org.omslab.core.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0097: the command, query, admin-view and metamodel APIs need a valid bearer token, through
 * the real filter chain and the real decoder (tokens from a local {@link TestJwtIssuer}); a REST
 * command's principal is the token's caller, and nothing else.
 */
class ApiAuthenticationIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TestJwtIssuer ISSUER = TestJwtIssuer.shared();

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        noAmbientCaller();
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    /** AC-1 */
    @Test
    void withoutATokenEveryApiAnswers401AndNothingIsWritten() throws Exception {
        String clOrdId = "CL-AUTH-" + UUID.randomUUID();
        String commandId = "C-" + UUID.randomUUID();
        unauthorized(mockMvc.perform(create(clOrdId, commandId)));
        assertNothingWritten(clOrdId, commandId);

        for (String path : List.of("/api/query/search", "/api/query/admin/outbox/summary", "/api/v1/metamodel",
                "/api/query/instruments?symbols=AAPL")) {
            unauthorized(mockMvc.perform(get(path)));
        }
    }

    static Stream<Arguments> invalidTokens() {
        return Stream.of(
                Arguments.of("expired", (Function<TestJwtIssuer, String>) issuer -> issuer.expired("trader-1")),
                Arguments.of("wrong issuer", (Function<TestJwtIssuer, String>) issuer -> issuer.wrongIssuer("trader-1")),
                Arguments.of("wrong audience", (Function<TestJwtIssuer, String>) issuer -> issuer.wrongAudience("trader-1")),
                Arguments.of("tampered signature", (Function<TestJwtIssuer, String>) issuer -> issuer.tampered("trader-1")),
                Arguments.of("not a JWT", (Function<TestJwtIssuer, String>) issuer -> "not-a-jwt"));
    }

    /** AC-2 */
    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidTokens")
    void invalidTokensAreRefusedAndNothingIsWritten(String name, Function<TestJwtIssuer, String> token) throws Exception {
        String clOrdId = "CL-AUTH-" + UUID.randomUUID();
        String commandId = "C-" + UUID.randomUUID();
        unauthorized(mockMvc.perform(create(clOrdId, commandId).header("Authorization", "Bearer " + token.apply(ISSUER))))
                .andExpect(header().string("WWW-Authenticate", startsWith("Bearer error=\"invalid_token\"")))
                .andExpect(jsonPath("$.detail").value("The bearer token is not valid"));
        assertNothingWritten(clOrdId, commandId);
    }

    /** AC-3 */
    @Test
    void restCommandsRecordTheTokenPrincipal() throws Exception {
        // create and cancel request need oms-client, accept oms-venue (SPEC-0098)
        String bearer = ISSUER.bearer("trader-1", OmsRole.CLIENT, OmsRole.VENUE);
        String clOrdId = "CL-AUTH-" + UUID.randomUUID();
        String body = mockMvc.perform(create(clOrdId, "C-" + UUID.randomUUID()).header("Authorization", bearer))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String orderId = JsonPath.read(body, "$.id");
        mockMvc.perform(execute("{\"type\":\"OrderAcceptCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId + "\"}")
                        .header("Authorization", bearer))
                .andExpect(status().isOk());
        mockMvc.perform(execute("{\"type\":\"OrderCancelRequestCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId + "\"}")
                        .header("Authorization", bearer))
                .andExpect(status().isOk());

        List<Map<String, Object>> events = jdbc.queryForList(
                "select source, principal from order_events where order_id = ?", orderId);
        List<Map<String, Object>> commands = jdbc.queryForList(
                "select source, principal from command_log where order_id = ?", orderId);
        assertTrue(events.size() >= 3, "create, accept and cancel request events: " + events);
        assertEquals(3, commands.size(), "three commands logged: " + commands);
        for (Map<String, Object> row : concat(events, commands)) {
            assertEquals("REST", row.get("source"), row.toString());
            assertEquals("trader-1", row.get("principal"), row.toString());
        }

        for (String view : List.of("events", "commands")) {
            JsonNode entries = JSON.readTree(mockMvc.perform(get("/api/query/orders/" + orderId + "/" + view)
                            .header("Authorization", bearer))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            assertFalse(entries.isEmpty(), view);
            for (JsonNode entry : entries) {
                assertEquals("trader-1", entry.get("principal").asString(), view + ": " + entry);
            }
        }
    }

    /** AC-4 */
    @Test
    void aSpoofedPrincipalIsIgnored() throws Exception {
        String clOrdId = "CL-AUTH-" + UUID.randomUUID();
        String body = mockMvc.perform(execute("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"principal\":\"someone-else\","
                                + "\"order\":" + order(clOrdId).replace("{\"sessionId\"", "{\"principal\":\"someone-else\",\"sessionId\"") + "}")
                        .header("Authorization", ISSUER.bearer("trader-1", OmsRole.CLIENT))
                        .header("X-Principal", "someone-else")
                        .header("producer", "someone-else"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String orderId = JsonPath.read(body, "$.id");

        assertEquals(List.of("trader-1"), jdbc.queryForList(
                "select distinct principal from order_events where order_id = ?", String.class, orderId));
        assertEquals(List.of("trader-1"), jdbc.queryForList(
                "select distinct principal from command_log where order_id = ?", String.class, orderId));
    }

    /** AC-5 (main instance): health needs no token. */
    @Test
    void actuatorHealthNeedsNoToken() throws Exception {
        mockMvc.perform(get("/actuator/health")).andExpect(status().is(not(401)));
    }

    /** The OpenAPI document is open and declares the bearer scheme, so Swagger UI can send a token. */
    @Test
    void apiDocsDeclareBearerAuth() throws Exception {
        JsonNode docs = JSON.readTree(mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode scheme = docs.path("components").path("securitySchemes").path("bearerAuth");
        assertEquals("http", scheme.path("type").asString(), docs.path("components").toString());
        assertEquals("bearer", scheme.path("scheme").asString());
        assertTrue(docs.path("security").toString().contains("bearerAuth"), docs.path("security").toString());
    }

    // --- helpers -------------------------------------------------------------------------------

    private static ResultActions unauthorized(ResultActions result) throws Exception {
        return result.andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", startsWith("Bearer")))
                .andExpect(jsonPath("$.type").value("urn:oms:error:unauthorized"));
    }

    private void assertNothingWritten(String clOrdId, String commandId) {
        assertEquals(0, jdbc.queryForObject("select count(*) from orders where cl_ord_id = ?", Integer.class, clOrdId));
        assertEquals(0, jdbc.queryForObject("select count(*) from order_events e join orders o on o.order_id = e.order_id"
                + " where o.cl_ord_id = ?", Integer.class, clOrdId));
        assertEquals(0, jdbc.queryForObject("select count(*) from command_log where command_id = ?", Integer.class, commandId));
    }

    private static MockHttpServletRequestBuilder create(String clOrdId, String commandId) {
        return execute("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"" + commandId + "\",\"order\":"
                + order(clOrdId) + "}");
    }

    private static String order(String clOrdId) {
        return "{\"sessionId\":\"SES-AUTH\",\"clOrdId\":\"" + clOrdId + "\",\"account\":\"ACC-SMOKE\",\"symbol\":\"AAPL\","
                + "\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"orderQty\":10,\"price\":170,\"timeInForce\":\"DAY\"}";
    }

    private static MockHttpServletRequestBuilder execute(String body) {
        return post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static <T> List<T> concat(List<T> a, List<T> b) {
        return Stream.concat(a.stream(), b.stream()).toList();
    }
}
