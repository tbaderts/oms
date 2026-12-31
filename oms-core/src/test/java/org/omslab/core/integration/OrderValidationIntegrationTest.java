package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0102 AC-1, AC-3, AC-4, AC-5 over HTTP: non-positive prices and unknown or inactive instruments
 * and accounts are refused with 400 / FAILED and nothing is written; a valid order for seeded
 * reference data is accepted as before.
 */
class OrderValidationIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    @Autowired WebApplicationContext webApplicationContext;
    @Autowired JdbcTemplate jdbc;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
    }

    @AfterEach
    void removeInactiveRows() {
        jdbc.update("delete from instrument where symbol = 'ZZZI'");
        jdbc.update("delete from account where account_id = 'ACC-INACTIVE'");
    }

    /** AC-1 */
    @ParameterizedTest
    @ValueSource(strings = {"0", "-1"})
    void limitOrderWithNonPositivePriceIsRefused(String price) throws Exception {
        assertRefusedAndNothingWritten(order("AAPL", "ACC-1", "LIMIT", price, null), "Price must be positive");
    }

    /** AC-3 */
    @Test
    void unknownInstrumentIsRefused() throws Exception {
        assertRefusedAndNothingWritten(order("ZZZZ", "ACC-1", "LIMIT", "170", null), "Unknown or inactive instrument: ZZZZ");
    }

    /** AC-3 */
    @Test
    void inactiveInstrumentIsRefused() throws Exception {
        jdbc.update("insert into instrument (symbol, name, active) values ('ZZZI', 'inactive test instrument', false)");
        assertRefusedAndNothingWritten(order("ZZZI", "ACC-1", "LIMIT", "170", null), "Unknown or inactive instrument: ZZZI");
    }

    /** AC-4 */
    @Test
    void unknownAccountIsRefused() throws Exception {
        assertRefusedAndNothingWritten(order("AAPL", "ACC-NOPE", "LIMIT", "170", null), "Unknown or inactive account: ACC-NOPE");
    }

    /** AC-4 */
    @Test
    void inactiveAccountIsRefused() throws Exception {
        jdbc.update("insert into account (account_id, name, active) values ('ACC-INACTIVE', 'inactive test account', false)");
        assertRefusedAndNothingWritten(order("AAPL", "ACC-INACTIVE", "LIMIT", "170", null),
                "Unknown or inactive account: ACC-INACTIVE");
    }

    /** AC-5: LIMIT, STOP and STOP_LIMIT with positive prices on seeded values are accepted as before. */
    @ParameterizedTest
    @ValueSource(strings = {"LIMIT", "STOP", "STOP_LIMIT"})
    void validOrderForSeededInstrumentAndAccountIsAccepted(String ordType) throws Exception {
        String price = "STOP".equals(ordType) ? null : "170";
        String stopPx = "LIMIT".equals(ordType) ? null : "160";
        Order order = order("AAPL", "ACC-1", ordType, price, stopPx);

        MockHttpServletResponse response = execute(order.json());

        assertEquals(201, response.getStatus(), response.getContentAsString());
        String orderId = JsonPath.read(response.getContentAsString(), "$.id");
        // A created order waits for its accept in UNACK, as before SPEC-0102.
        assertEquals("UNACK", jdbc.queryForObject("select state from orders where order_id = ?", String.class, orderId));
        assertEquals(1, count("select count(*) from order_events where order_id = ?", orderId));
        assertEquals(1, count("select count(*) from order_events where command_id = ?", order.commandId()));
    }

    /** SPEC-0123 AC-3: a symbol imported from the price service's listing (changelog 029) is accepted. */
    @Test
    void importedInstrumentIsAccepted() throws Exception {
        Order order = order("F", "ACC-1", "LIMIT", "12", null);

        MockHttpServletResponse response = execute(order.json());

        assertEquals(201, response.getStatus(), response.getContentAsString());
        String orderId = JsonPath.read(response.getContentAsString(), "$.id");
        assertEquals("F", jdbc.queryForObject("select symbol from orders where order_id = ?", String.class, orderId));
    }

    // --- helpers -------------------------------------------------------------------------------

    record Order(String clOrdId, String commandId, String correlationId, String json) {
    }

    private static Order order(String symbol, String account, String ordType, String price, String stopPx) {
        String clOrdId = "CL-VAL-" + UUID.randomUUID();
        String commandId = "CMD-VAL-" + UUID.randomUUID();
        String correlationId = "COR-VAL-" + UUID.randomUUID();
        String json = "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"" + commandId
                + "\",\"correlationId\":\"" + correlationId + "\",\"order\":{"
                + "\"sessionId\":\"SES-VAL\",\"clOrdId\":\"" + clOrdId + "\",\"account\":\"" + account + "\","
                + "\"symbol\":\"" + symbol + "\",\"side\":\"BUY\",\"ordType\":\"" + ordType + "\",\"orderQty\":100,"
                + (price != null ? "\"price\":" + price + "," : "")
                + (stopPx != null ? "\"stopPx\":" + stopPx + "," : "")
                + "\"timeInForce\":\"DAY\"}}";
        return new Order(clOrdId, commandId, correlationId, json);
    }

    private void assertRefusedAndNothingWritten(Order order, String message) throws Exception {
        MockHttpServletResponse response = execute(order.json());

        assertEquals(400, response.getStatus(), response.getContentAsString());
        assertEquals("FAILED", JsonPath.read(response.getContentAsString(), "$.status"));
        String actual = JsonPath.read(response.getContentAsString(), "$.message");
        assertTrue(actual.contains(message), actual);
        assertEquals(0, count("select count(*) from orders where cl_ord_id = ?", order.clOrdId()), "no order");
        assertEquals(0, count("select count(*) from order_events where command_id = ?", order.commandId()), "no event");
        assertEquals(0, count("select count(*) from outbox where correlation_id = ?", order.correlationId()), "no outbox row");
    }

    private MockHttpServletResponse execute(String body) throws Exception {
        return mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse();
    }

    private int count(String sql, Object... args) {
        Integer count = jdbc.queryForObject(sql, Integer.class, args);
        return count != null ? count : 0;
    }
}
