package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.Side;
import org.example.common.model.cmd.TimeInForce;
import org.example.common.model.msg.OrderMessage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0089: every order carries an expireTime computed from its time in force, in the database,
 * the query API and the published OrderMessage; GTD orders need a future one; tifTimestamp is gone.
 * The end of day here is the default, 17:00 America/New_York.
 */
class OrderExpireTimeIntegrationTest extends AbstractOrderTreeIntegrationTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 2);

    @Autowired JdbcTemplate jdbc;

    private static Instant ny(LocalDate date, String time) {
        return LocalDateTime.of(date, java.time.LocalTime.parse(time)).atZone(NY).toInstant();
    }

    private static org.example.common.model.cmd.Order order(TimeInForce tif, Instant expireTime) {
        return new org.example.common.model.cmd.Order()
                .clOrdId("CL-" + UUID.randomUUID())
                .sessionId("SES-EXP")
                .account("ACC-EXP")
                .symbol("AAPL")
                .side(Side.BUY)
                .ordType(OrdType.LIMIT)
                .price(new BigDecimal("170"))
                .orderQty(new BigDecimal("100"))
                .timeInForce(tif)
                .expireTime(expireTime != null ? expireTime.atOffset(java.time.ZoneOffset.UTC) : null);
    }

    private String create(org.example.common.model.cmd.Order order, Instant receivedTime) {
        var result = orderCreateCommandProcessor.process(new OrderCreateCmd().type("OrderCreateCmd").order(order), receivedTime);
        assertTrue(result.isSuccess(), result.getErrorMessage());
        return result.getOrderId();
    }

    private Instant persistedExpireTime(String orderId) {
        return orderRepository.findByOrderId(orderId).orElseThrow().getExpireTime();
    }

    private Map<String, Object> queried(String orderId) throws Exception {
        String body = mockMvc().perform(get("/api/query/orders/" + orderId))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$");
    }

    // AC-1
    @Test
    void dayOrderCarriesTodaysCutoffInDbQueryAndMessage() throws Exception {
        Instant cutoff = ny(DAY, "17:00");
        String orderId = create(order(TimeInForce.DAY, null), ny(DAY, "10:00"));

        assertEquals(cutoff, persistedExpireTime(orderId));
        assertEquals(cutoff, OffsetDateTime.parse((String) queried(orderId).get("expireTime")).toInstant());
        OrderMessage message = (OrderMessage) awaitOrderRecord(orderId, m -> true).value();
        assertEquals(cutoff, message.getExpireTime());

        // received after the cutoff: the next day's
        String late = create(order(TimeInForce.DAY, null), ny(DAY, "17:30"));
        assertEquals(ny(DAY.plusDays(1), "17:00"), persistedExpireTime(late));
        // no time in force is DAY
        String noTif = create(order(null, null), ny(DAY, "10:00"));
        assertEquals(cutoff, persistedExpireTime(noTif));
    }

    // AC-2
    @Test
    void sessionBoundOrderExpiresAtTheCutoff() {
        String orderId = create(order(TimeInForce.AT_THE_CLOSE, null), ny(DAY, "10:00"));

        assertEquals(ny(DAY, "17:00"), persistedExpireTime(orderId));
    }

    // SPEC-0093 AC-4: GOOD_TILL_CANCEL is withdrawn; a new one is refused and nothing is stored.
    @Test
    void goodTillCancelOrderIsRejected() {
        var order = order(TimeInForce.GOOD_TILL_CANCEL, null);
        long eventsBefore = jdbc.queryForObject("select count(*) from order_events", Long.class);

        var result = orderCreateCommandProcessor.process(new OrderCreateCmd().type("OrderCreateCmd").order(order), ny(DAY, "10:00"));

        assertFalse(result.isSuccess());
        assertEquals(org.example.oms.service.command.tasks.ValidateOrderTask.GTC_NOT_SUPPORTED, result.getErrorMessage());
        assertEquals(0, jdbc.queryForObject("select count(*) from orders where cl_ord_id = ?", Integer.class, order.getClOrdId()));
        assertEquals(eventsBefore, jdbc.queryForObject("select count(*) from order_events", Long.class));
    }

    // AC-4
    @Test
    void gtdKeepsClientExpireTimeAndDayIgnoresIt() {
        Instant client = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);

        String gtd = create(order(TimeInForce.GOOD_TILL_DATE, client), ny(DAY, "10:00"));
        String day = create(order(TimeInForce.DAY, client), ny(DAY, "10:00"));

        assertEquals(client, persistedExpireTime(gtd));
        assertEquals(ny(DAY, "17:00"), persistedExpireTime(day));
    }

    // AC-5
    @Test
    void gtdWithoutOrPastExpireTimeIsRejectedOverRest() throws Exception {
        for (String expireTime : new String[] {null, Instant.now().minusSeconds(60).toString()}) {
            String clOrdId = "CL-" + UUID.randomUUID();
            String body = "{\"type\":\"OrderCreateCmd\",\"version\":\"1.0.0\",\"order\":{"
                    + "\"sessionId\":\"SES-EXP\",\"clOrdId\":\"" + clOrdId + "\",\"account\":\"ACC-EXP\","
                    + "\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"orderQty\":100,\"price\":170,"
                    + "\"timeInForce\":\"GOOD_TILL_DATE\""
                    + (expireTime != null ? ",\"expireTime\":\"" + expireTime + "\"" : "") + "}}";

            long eventsBefore = jdbc.queryForObject("select count(*) from order_events", Long.class);
            MvcResult result = mockMvc().perform(post("/api/command/execute")
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();

            String response = result.getResponse().getContentAsString();
            assertEquals(400, result.getResponse().getStatus(), response);
            assertTrue(response.contains("expireTime"), response);
            assertEquals(0, jdbc.queryForObject(
                    "select count(*) from orders where cl_ord_id = ?", Integer.class, clOrdId));
            assertEquals(eventsBefore, jdbc.queryForObject("select count(*) from order_events", Long.class),
                    "no event appended by the refused create");
        }
    }

    // AC-9
    @Test
    void queryApiOrderHasNoTifTimestamp() throws Exception {
        String orderId = create(order(TimeInForce.DAY, null), ny(DAY, "10:00"));

        Map<String, Object> order = queried(orderId);

        assertEquals(orderId, order.get("orderId"));
        assertFalse(order.containsKey("tifTimestamp"), order.keySet().toString());
    }
}
