package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;

import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.oms.OmsApplication;
import org.example.oms.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0021 AC-5, AC-6, AC-7: one order and an order tree are read through the contracted query
 * operations {@code GET /api/query/orders/{orderId}} and {@code GET /api/query/orders/{orderId}/tree};
 * the hidden {@code /api/orders/**} endpoints are gone.
 */
// Reads the query API without the security chain, entitled to every account (SPEC-0105).
@org.example.oms.testsupport.WithEveryOmsRole
@SpringBootTest(classes = OmsApplication.class)
@Testcontainers
@Tag("integration")
class OrderTreeQueryIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("oms")
                    .withUsername("oms")
                    .withPassword("oms");

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("kafka.enabled", () -> "false");
    }

    @Autowired private WebApplicationContext webApplicationContext;
    @Autowired private OrderRepository orderRepository;
    @Autowired private JdbcTemplate jdbc;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        jdbc.update("delete from orders");
        // Saved in this order, so ids ascend R < C1 < C2 < G < X.
        orderRepository.save(order("R", null, null));
        orderRepository.save(order("C1", "R", "R"));
        orderRepository.save(order("C2", "R", "R"));
        orderRepository.save(order("G", "C1", "R"));
        orderRepository.save(order("X", null, null));
        // R has had three events; X none yet.
        jdbc.update("update orders set tx_nr = 3 where order_id = 'R'");
    }

    @Test
    void getOrderReturnsOrderWithEventVersion() throws Exception {
        String body = mvc.perform(get("/api/query/orders/R")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertEquals("R", JsonPath.read(body, "$.orderId"));
        assertEquals("AAPL", JsonPath.read(body, "$.symbol"));
        assertEquals("CL-R", JsonPath.read(body, "$.clOrdId"));
        assertEquals(3, ((Number) JsonPath.read(body, "$.eventVersion")).intValue());

        String x = mvc.perform(get("/api/query/orders/X")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        // null fields are omitted from the JSON: no eventVersion before the first event
        assertNull(JsonPath.parse(x).read("$", java.util.Map.class).get("eventVersion"), "no events yet: no eventVersion");
    }

    @Test
    void getOrderUnknownIs404Problem() throws Exception {
        assertNotFoundProblem(mvc.perform(get("/api/query/orders/NOPE")).andReturn());
    }

    @Test
    void treeReturnsRootAndAllDescendants() throws Exception {
        String body = mvc.perform(get("/api/query/orders/R/tree")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<String> ids = JsonPath.read(body, "$[*].orderId");
        assertEquals(List.of("R", "C1", "C2", "G"), ids, "root first, then descendants in creation order");
        List<java.util.Map<String, Object>> orders = JsonPath.read(body, "$");
        List<Object> parents = orders.stream().map(o -> o.get("parentOrderId")).toList();
        assertEquals(java.util.Arrays.asList(null, "R", "R", "C1"), parents);
        assertEquals(3, ((Number) JsonPath.read(body, "$[0].eventVersion")).intValue());
    }

    @Test
    void treeOfLeafIsItself() throws Exception {
        String body = mvc.perform(get("/api/query/orders/X/tree")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertEquals(List.of("X"), JsonPath.read(body, "$[*].orderId"));
    }

    @Test
    void treeUnknownIs404() throws Exception {
        assertNotFoundProblem(mvc.perform(get("/api/query/orders/NOPE/tree")).andReturn());
    }

    @Test
    void hiddenOrderEndpointsAreGone() throws Exception {
        mvc.perform(get("/api/orders")).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/orderId/R")).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/1")).andExpect(status().isNotFound());
    }

    @Test
    void apiDocsListNewOperations() throws Exception {
        String docs = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> operationIds = JsonPath.read(docs, "$.paths.*.*.operationId");
        assertTrue(operationIds.contains("getOrder"), () -> "getOrder in " + operationIds);
        assertTrue(operationIds.contains("getOrderTree"), () -> "getOrderTree in " + operationIds);
    }

    private static void assertNotFoundProblem(MvcResult result) throws Exception {
        assertEquals(404, result.getResponse().getStatus());
        assertTrue(result.getResponse().getContentType().startsWith("application/problem+json"),
                () -> "content type " + result.getResponse().getContentType());
        String body = result.getResponse().getContentAsString();
        assertEquals("urn:oms:error:not-found", JsonPath.read(body, "$.type"));
        assertTrue(((String) JsonPath.read(body, "$.detail")).contains("NOPE"));
    }

    private static Order order(String orderId, String parentOrderId, String rootOrderId) {
        return Order.builder()
                .orderId(orderId)
                .parentOrderId(parentOrderId)
                .rootOrderId(rootOrderId)
                .sessionId("S-TREE")
                .clOrdId("CL-" + orderId)
                .account("ACCT-1")
                .symbol("AAPL")
                .ordType(org.example.common.model.OrdType.LIMIT)
                .side(org.example.common.model.Side.BUY)
                .orderQty(new BigDecimal("10.0000"))
                .price(new BigDecimal("100.00"))
                .cumQty(BigDecimal.ZERO)
                .leavesQty(new BigDecimal("10.0000"))
                .state(State.NEW)
                .build();
    }
}
