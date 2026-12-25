package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.example.oms.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0103 over HTTP: the pre-trade limits refuse an order beyond its account's order quantity,
 * order notional or open exposure limit, or of an account without limits, with 400 / FAILED and
 * nothing written (AC-1, AC-2, AC-3, AC-4, AC-7); MARKET orders are valued at the price service's last
 * (AC-5, stubbed here by {@link StubReferencePrices}); market orders placed from a client order count
 * once (AC-11); every refusal is counted by limit type on /actuator/prometheus (AC-10).
 *
 * <p>Every test uses an account of its own, with limits of 1,000 a time, 100,000 USD notional and
 * 150,000 USD open exposure unless it says otherwise.
 */
class PreTradeLimitIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    static final BigDecimal MAX_QTY = new BigDecimal("1000");
    static final BigDecimal MAX_NOTIONAL = new BigDecimal("100000");
    static final BigDecimal MAX_EXPOSURE = new BigDecimal("150000");

    @Autowired WebApplicationContext webApplicationContext;
    @Autowired JdbcTemplate jdbc;
    @Autowired OrderRepository orderRepository;

    private MockMvc mockMvc;
    private String account;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        account = ReferenceDataFixtures.accountWithLimits(jdbc, "ACC-PTL-" + UUID.randomUUID(),
                MAX_QTY, MAX_NOTIONAL, MAX_EXPOSURE, "USD");
    }

    /** AC-1 */
    @Test
    void orderQuantityAboveLimitIsRefusedAndExactLimitAccepted() throws Exception {
        Create tooMany = create().qty("1001").price("1");
        assertRefusedAndNothingWritten(tooMany,
                "Account " + account + ": order quantity 1001 exceeds the maximum order quantity limit of 1000");

        assertAccepted(create().qty("1000").price("1"));
    }

    /** AC-2 */
    @Test
    void orderNotionalAboveLimitIsRefusedAndStopValuedAtStopPx() throws Exception {
        assertRefusedAndNothingWritten(create().qty("1000").price("100.01"),
                "Account " + account + ": order notional 100010 USD exceeds the maximum order notional limit of 100000 USD");

        assertAccepted(create().ordType("STOP").qty("1000").stopPx("100.00"));
    }

    /** AC-7 */
    @Test
    void accountWithoutLimitRecordIsRefused() throws Exception {
        String unlimited = ReferenceDataFixtures.accountWithoutLimits(jdbc, "ACC-PTL-NOLIM-" + UUID.randomUUID());

        assertRefusedAndNothingWritten(create().account(unlimited).qty("1").price("1"),
                "Account " + unlimited + " has no pre-trade limits");
    }

    /** A resent accepted create at the exposure limit is still answered as a duplicate, not a limit refusal. */
    @Test
    void resentCreateIsStillReportedAsDuplicate() throws Exception {
        Create first = create().qty("1000").price("100");
        assertAccepted(first);
        assertAccepted(create().qty("500").price("100"));

        // same sessionId and clOrdId, new commandId: over the exposure limit if it were judged again
        Create resent = first.withCommandId("CMD-PTL-" + UUID.randomUUID());
        MockHttpServletResponse response = execute(resent.json());

        // As before SPEC-0103: persist's unique key reports it as a duplicate order (400 FAILED for a new
        // commandId; a repeated commandId is a 409), never as a limit refusal.
        String message = JsonPath.read(response.getContentAsString(), "$.message");
        assertTrue(message.contains("Duplicate order for sessionId=SES-PTL and clOrdId=" + first.clOrdId), message);
        assertTrue(!message.contains("exposure"), message);
        assertEquals(1, count("select count(*) from orders where cl_ord_id = ?", first.clOrdId));
    }

    /** AC-3: refused while the first order is open; accepted once it is cancelled. */
    @Test
    void openExposureRefusesUntilFirstOrderCancelled() throws Exception {
        String first = assertAccepted(create().qty("1000").price("100"));
        accept(first);
        assertRefusedAndNothingWritten(create().qty("600").price("100"),
                "Account " + account + ": open exposure 100000 USD plus this order's 60000 USD exceeds the maximum "
                        + "open exposure limit of 150000 USD");

        command("{\"type\":\"OrderCancelCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"version\":\"1.0.0\",\"orderId\":\"" + first + "\"}");
        assertEquals("CXL", state(first));

        assertAccepted(create().qty("600").price("100"));
    }

    /** AC-3: refused while the first order is open; accepted once it is fully filled. */
    @Test
    void openExposureReleasedWhenFirstOrderFilled() throws Exception {
        String first = assertAccepted(create().qty("1000").price("100"));
        accept(first);
        assertRefusedAndNothingWritten(create().qty("600").price("100"), "maximum open exposure limit");

        fill(first, "1000");
        assertEquals("FILLED", state(first));

        assertAccepted(create().qty("600").price("100"));
    }

    /** AC-4: a partial fill of 600 leaves 400 open (40,000); 1,000 @ 100 more reaches 140,000. */
    @Test
    void partialFillReducesExposure() throws Exception {
        String first = assertAccepted(create().qty("1000").price("100"));
        accept(first);
        fill(first, "600");
        assertEquals(0, new BigDecimal("40000").compareTo(orderRepository.sumOpenExposure(account)));

        assertAccepted(create().qty("1000").price("100"));
        assertEquals(0, new BigDecimal("140000").compareTo(orderRepository.sumOpenExposure(account)));
    }

    /** AC-11: a market order placed from a client order adds nothing to the client order's exposure. */
    @Test
    void placedMarketOrderNotCountedTwice() throws Exception {
        String client = assertAccepted(create().leg("CLI").qty("1000").price("100"));
        assertEquals(0, new BigDecimal("100000").compareTo(orderRepository.sumOpenExposure(account)));

        MockHttpServletResponse placed = execute("{\"type\":\"OrderPlaceCmd\",\"commandId\":\"" + UUID.randomUUID()
                + "\",\"orderId\":\"" + client + "\",\"orderQty\":500}");
        assertTrue(placed.getStatus() < 300, placed.getContentAsString());
        assertEquals(1, count("select count(*) from orders where parent_order_id = ?", client), "one market order placed");

        assertEquals(0, new BigDecimal("100000").compareTo(orderRepository.sumOpenExposure(account)));
        assertAccepted(create().qty("500").price("100"));
    }

    /** AC-5: a MARKET order is valued at the quote's last; a LIMIT order never asks the price service. */
    @Test
    void marketOrderValuedAtQuoteLastAndLimitOrderDoesNotAskPriceService() throws Exception {
        assertAccepted(create().symbol("MSFT").qty("10").price("100"));
        assertEquals(java.util.List.of(), referencePrices.requested(), "a LIMIT create asks nothing");

        referencePrices.quote("AAPL", new BigDecimal("50"));
        assertRefusedAndNothingWritten(create().ordType("MARKET").qty("3000"),
                "Account " + account + ": order quantity 3000 exceeds the maximum order quantity limit of 1000");

        ReferenceDataFixtures.accountWithLimits(jdbc, account, new BigDecimal("10000"), MAX_NOTIONAL, MAX_EXPOSURE, "USD");
        // 3,000 × 50 = 150,000 > 100,000
        assertRefusedAndNothingWritten(create().ordType("MARKET").qty("3000"),
                "Account " + account + ": order notional 150000 USD exceeds the maximum order notional limit of 100000 USD");

        // 2,000 × 50 = 100,000: accepted, and its reference price is stored (open now 101,000)
        String market = assertAccepted(create().ordType("MARKET").qty("2000"));
        assertEquals(0, new BigDecimal("50").compareTo(
                jdbc.queryForObject("select reference_px from orders where order_id = ?", BigDecimal.class, market)));
        assertEquals(0, new BigDecimal("101000").compareTo(orderRepository.sumOpenExposure(account)));

        // 1,000 × 50 = 50,000 more: 151,000 > 150,000
        assertRefusedAndNothingWritten(create().ordType("MARKET").qty("1000"),
                "Account " + account + ": open exposure 101000 USD plus this order's 50000 USD exceeds the maximum "
                        + "open exposure limit of 150000 USD");
        assertEquals(java.util.List.of("AAPL", "AAPL", "AAPL", "AAPL"), referencePrices.requested(),
                "one quote per MARKET create");
    }

    /**
     * SPEC-0138 AC-3: the price fetched before the transaction is the one the rule uses: one call per
     * MARKET create, accepted or refused, and the accepted order stores it as its reference price.
     */
    @Test
    void marketCreateAsksForItsPriceOnce() throws Exception {
        referencePrices.quote("AAPL", new BigDecimal("50"));
        String market = assertAccepted(create().ordType("MARKET").qty("10"));
        assertEquals(java.util.List.of("AAPL"), referencePrices.requested(), "one call for the accepted create");
        assertEquals(0, new BigDecimal("50").compareTo(
                jdbc.queryForObject("select reference_px from orders where order_id = ?", BigDecimal.class, market)));

        referencePrices.answer("INTC", org.example.oms.service.limits.ReferencePrice.noQuote());
        assertRefusedAndNothingWritten(create().ordType("MARKET").symbol("INTC").qty("1"),
                "No reference price is available for INTC: the price service has no quote");
        assertEquals(java.util.List.of("AAPL", "INTC"), referencePrices.requested(), "one call for the refused create");
    }

    /** SPEC-0138 AC-3: creates with a price of their own, and other commands, ask the price service nothing. */
    @Test
    void limitCreateAsksForNoPrice() throws Exception {
        String limit = assertAccepted(create().qty("10").price("100"));
        assertAccepted(create().ordType("STOP").qty("10").stopPx("100"));
        assertAccepted(create().ordType("STOP_LIMIT").qty("10").price("100").stopPx("99"));
        accept(limit);

        assertEquals(java.util.List.of(), referencePrices.requested());
    }

    /** AC-6 (stubbed price service): no quote or unavailable refuses a MARKET order. */
    @Test
    void marketOrderWithoutReferencePriceIsRefused() throws Exception {
        referencePrices.answer("INTC", org.example.oms.service.limits.ReferencePrice.noQuote());
        referencePrices.answer("IBM", org.example.oms.service.limits.ReferencePrice.unavailable());

        assertRefusedAndNothingWritten(create().ordType("MARKET").symbol("INTC").qty("1"),
                "No reference price is available for INTC: the price service has no quote");
        assertRefusedAndNothingWritten(create().ordType("MARKET").symbol("IBM").qty("1"),
                "No reference price is available for IBM: the price service is unavailable");
    }

    /** AC-10: one refusal each of quantity, notional and exposure raises each counter by one. */
    @Test
    void refusalCounterIncrementsPerLimitType() throws Exception {
        double qtyBefore = refusals("order_qty");
        double notionalBefore = refusals("order_notional");
        double exposureBefore = refusals("open_exposure");

        assertRefusedAndNothingWritten(create().qty("1001").price("1"), "maximum order quantity limit");
        assertRefusedAndNothingWritten(create().qty("1000").price("100.01"), "maximum order notional limit");
        assertAccepted(create().qty("1000").price("100"));
        assertRefusedAndNothingWritten(create().qty("600").price("100"), "maximum open exposure limit");

        assertEquals(qtyBefore + 1, refusals("order_qty"));
        assertEquals(notionalBefore + 1, refusals("order_notional"));
        assertEquals(exposureBefore + 1, refusals("open_exposure"));
    }

    // --- helpers -------------------------------------------------------------------------------

    /** An OrderCreateCmd under construction: LIMIT BUY AAPL DAY for the test's account unless changed. */
    final class Create {
        String clOrdId = "CL-PTL-" + UUID.randomUUID();
        String commandId = "CMD-PTL-" + UUID.randomUUID();
        String correlationId = "COR-PTL-" + UUID.randomUUID();
        String account = PreTradeLimitIntegrationTest.this.account;
        String symbol = "AAPL";
        String ordType = "LIMIT";
        String leg;
        String qty = "100";
        String price;
        String stopPx;

        Create account(String value) { account = value; return this; }
        Create symbol(String value) { symbol = value; return this; }
        Create ordType(String value) { ordType = value; return this; }
        Create leg(String value) { leg = value; return this; }
        Create qty(String value) { qty = value; return this; }
        Create price(String value) { price = value; return this; }
        Create stopPx(String value) { stopPx = value; return this; }

        Create withCommandId(String value) {
            Create copy = new Create();
            copy.clOrdId = clOrdId;
            copy.commandId = value;
            copy.account = account;
            copy.symbol = symbol;
            copy.ordType = ordType;
            copy.leg = leg;
            copy.qty = qty;
            copy.price = price;
            copy.stopPx = stopPx;
            return copy;
        }

        String json() {
            return "{\"type\":\"OrderCreateCmd\",\"version\":\"1.0.0\",\"commandId\":\"" + commandId
                    + "\",\"correlationId\":\"" + correlationId + "\",\"order\":{"
                    + "\"sessionId\":\"SES-PTL\",\"clOrdId\":\"" + clOrdId + "\",\"account\":\"" + account + "\","
                    + "\"symbol\":\"" + symbol + "\",\"side\":\"BUY\",\"ordType\":\"" + ordType + "\",\"orderQty\":" + qty + ","
                    + (leg != null ? "\"leg\":\"" + leg + "\"," : "")
                    + (price != null ? "\"price\":" + price + "," : "")
                    + (stopPx != null ? "\"stopPx\":" + stopPx + "," : "")
                    + "\"timeInForce\":\"DAY\"}}";
        }
    }

    Create create() {
        return new Create();
    }

    private String assertAccepted(Create create) throws Exception {
        MockHttpServletResponse response = execute(create.json());
        assertEquals(201, response.getStatus(), response.getContentAsString());
        return JsonPath.read(response.getContentAsString(), "$.id");
    }

    private void assertRefusedAndNothingWritten(Create create, String message) throws Exception {
        MockHttpServletResponse response = execute(create.json());

        assertEquals(400, response.getStatus(), response.getContentAsString());
        assertEquals("FAILED", JsonPath.read(response.getContentAsString(), "$.status"));
        String actual = JsonPath.read(response.getContentAsString(), "$.message");
        assertTrue(actual.contains(message), actual);
        assertEquals(0, count("select count(*) from orders where cl_ord_id = ?", create.clOrdId), "no order");
        assertEquals(0, count("select count(*) from order_events where command_id = ?", create.commandId), "no event");
        assertEquals(0, count("select count(*) from outbox where correlation_id = ?", create.correlationId), "no outbox row");
    }

    private void accept(String orderId) throws Exception {
        command("{\"type\":\"OrderAcceptCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"version\":\"1.0.0\",\"orderId\":\"" + orderId + "\"}");
        assertEquals("LIVE", state(orderId));
    }

    private void fill(String orderId, String qty) throws Exception {
        command("{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"version\":\"1.0.0\",\"execution\":{\"symbol\":\"AAPL\","
                + "\"execId\":\"EX-" + UUID.randomUUID() + "\",\"orderId\":\"" + orderId + "\","
                + "\"lastQty\":" + qty + ",\"lastPx\":100,\"execType\":\"F\",\"lastMkt\":\"XSIM\"}}");
    }

    private void command(String json) throws Exception {
        MockHttpServletResponse response = execute(json);
        assertTrue(response.getStatus() < 300, response.getStatus() + " " + response.getContentAsString());
    }

    private String state(String orderId) {
        return jdbc.queryForObject("select state from orders where order_id = ?", String.class, orderId);
    }

    private double refusals(String limit) throws Exception {
        String prometheus = mockMvc.perform(get("/actuator/prometheus")).andReturn().getResponse().getContentAsString();
        Matcher matcher = Pattern.compile("^oms_pretrade_limit_refusals_total\\{[^}]*limit=\"" + limit + "\"[^}]*\\} (\\S+)$",
                Pattern.MULTILINE).matcher(prometheus);
        assertTrue(matcher.find(), "no oms_pretrade_limit_refusals_total{limit=\"" + limit + "\"} on /actuator/prometheus");
        return Double.parseDouble(matcher.group(1));
    }

    private MockHttpServletResponse execute(String body) throws Exception {
        return mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse();
    }

    private long count(String sql, Object... args) {
        Long count = jdbc.queryForObject(sql, Long.class, args);
        return count != null ? count : 0;
    }
}
