package org.example.oms.service.place;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;

import org.example.common.model.Leg;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.Side;
import org.example.common.model.State;
import org.example.common.model.TimeInForce;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.util.OrderIds;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.place.tasks.BuildMarketOrderTask;
import org.example.oms.service.place.tasks.PlaceOrderTask;
import org.junit.jupiter.api.Test;

/** SPEC-0022 AC-3: a market order takes its client order's identity, with the command's overrides. */
class BuildMarketOrderTaskTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private static final java.time.ZoneId NY = java.time.ZoneId.of("America/New_York");
    private static final Instant RECEIVED = java.time.LocalDateTime.parse("2026-12-02T10:00").atZone(NY).toInstant();
    private final BuildMarketOrderTask task = new BuildMarketOrderTask(orders,
            new org.example.oms.service.endofday.ExpireTimePolicy("17:00", NY),
            java.time.Clock.fixed(RECEIVED, java.time.ZoneOffset.UTC));

    private final Order client = Order.builder()
            .id(7L).orderId("C").rootOrderId("C").leg(Leg.CLI).state(State.LIVE).txNr(3)
            .sessionId("SES").clOrdId("CL-1").account("ACC").side(Side.BUY)
            .symbol("AAPL").securityId("US0378331005").settlCurrency("USD")
            .ordType(OrdType.LIMIT).price(new BigDecimal("170")).timeInForce(TimeInForce.DAY).exDestination("XNAS")
            .orderQty(new BigDecimal("1000")).placeQty(new BigDecimal("400")).cumQty(new BigDecimal("50"))
            .leavesQty(new BigDecimal("950")).ackTime(Instant.now()).text("client note")
            // a DAY client order received at RECEIVED: that day's cutoff (SPEC-0089)
            .expireTime(ny("2026-12-02T17:00"))
            .build();

    private static Instant ny(String localDateTime) {
        return java.time.LocalDateTime.parse(localDateTime).atZone(NY).toInstant();
    }

    private OrderTaskContext context(OrderPlaceCmd command) {
        OrderTaskContext context = new OrderTaskContext(client);
        context.setCommand(command);
        context.put(PlaceOrderTask.CLIENT, client);
        return context;
    }

    @Test
    void copiesClientFieldsAndAppliesOverrides() {
        when(orders.countByParentOrderId("C")).thenReturn(2L);
        OrderTaskContext context = context(new OrderPlaceCmd().orderId("C").orderQty(new BigDecimal("300"))
                .ordType(org.example.common.model.cmd.OrdType.MARKET).exDestination("XSIM"));

        assertTrue(task.execute(context).isSuccess());

        Order market = context.getOrder();
        assertNull(market.getId(), "a new row");
        assertNotEquals("C", market.getOrderId());
        assertTrue(OrderIds.ULID.matcher(market.getOrderId()).matches(), market.getOrderId());
        assertEquals(Leg.MKT, market.getLeg());
        assertEquals("C", market.getParentOrderId());
        assertEquals("C", market.getRootOrderId());
        assertEquals("CL-1-3", market.getClOrdId(), "the client's clOrdId and the child's number");
        assertEquals(0, new BigDecimal("300").compareTo(market.getOrderQty()));
        // copied
        assertEquals("SES", market.getSessionId());
        assertEquals("ACC", market.getAccount());
        assertEquals(Side.BUY, market.getSide());
        assertEquals("AAPL", market.getSymbol());
        assertEquals("US0378331005", market.getSecurityId());
        assertEquals("USD", market.getSettlCurrency());
        assertEquals(TimeInForce.DAY, market.getTimeInForce(), "not overridden");
        assertNull(market.getPrice(), "a MARKET override carries no limit price (design D17)");
        // overridden
        assertEquals(OrdType.MARKET, market.getOrdType());
        assertEquals("XSIM", market.getExDestination());
        // a market order starts with nothing of the client's progress
        assertNull(market.getState());
        assertNull(market.getPlaceQty());
        assertNull(market.getCumQty());
        assertNull(market.getAckTime());
        assertNull(market.getText());
        assertEquals(0L, market.getTxNr());
        assertSame(client, context.<Order>get(PlaceOrderTask.CLIENT).orElseThrow(), "the client stays in the context");
    }

    @Test
    void keepsTheClientsPriceWithoutAnOverride() {
        OrderTaskContext context = context(new OrderPlaceCmd().orderId("C").orderQty(new BigDecimal("100")));

        assertTrue(task.execute(context).isSuccess());

        assertEquals(OrdType.LIMIT, context.getOrder().getOrdType());
        assertEquals(0, new BigDecimal("170").compareTo(context.getOrder().getPrice()));
    }

    /** Design D16: a suffix another order of the session holds is skipped. */
    @Test
    void skipsClOrdIdsTheSessionAlreadyHolds() {
        when(orders.countByParentOrderId("C")).thenReturn(0L);
        when(orders.existsBySessionIdAndClOrdId("SES", "CL-1-1")).thenReturn(true);
        when(orders.existsBySessionIdAndClOrdId("SES", "CL-1-2")).thenReturn(true);
        OrderTaskContext context = context(new OrderPlaceCmd().orderId("C").orderQty(new BigDecimal("100")));

        assertTrue(task.execute(context).isSuccess());

        assertEquals("CL-1-3", context.getOrder().getClOrdId());
    }

    /** Places 100 from {@code from} with this time in force (null: none), received at RECEIVED. */
    private OrderTaskContext place(Order from, org.example.common.model.cmd.TimeInForce timeInForce) {
        OrderTaskContext context = new OrderTaskContext(from);
        context.setCommand(new OrderPlaceCmd().orderId("C").orderQty(new BigDecimal("100")).timeInForce(timeInForce));
        context.put(PlaceOrderTask.CLIENT, from);
        context.setReceivedTime(RECEIVED);
        return context;
    }

    /**
     * SPEC-0093 AC-7 (F7): a market order's own time in force cannot outlive its client order. A GTD
     * client expiring at noon caps a DAY market order whose own rule gives 17:00.
     */
    @Test
    void capsAtClientExpireTime() {
        Instant noon = ny("2026-12-02T12:00");
        OrderTaskContext context = place(client.toBuilder().timeInForce(TimeInForce.GOOD_TILL_DATE).expireTime(noon).build(),
                org.example.common.model.cmd.TimeInForce.DAY);

        assertTrue(task.execute(context).isSuccess(), context.getErrorMessage());

        assertEquals(TimeInForce.DAY, context.getOrder().getTimeInForce());
        assertEquals(noon, context.getOrder().getExpireTime());
    }

    /** SPEC-0093 AC-7: an own rule earlier than the client's expire time is kept. */
    @Test
    void keepsEarlierOwnExpireTime() {
        OrderTaskContext context = place(client.toBuilder().timeInForce(TimeInForce.GOOD_TILL_DATE)
                .expireTime(ny("2026-12-10T17:00")).build(), org.example.common.model.cmd.TimeInForce.IMMEDIATE_OR_CANCEL);

        assertTrue(task.execute(context).isSuccess(), context.getErrorMessage());

        assertEquals(ny("2026-12-02T17:00"), context.getOrder().getExpireTime());
    }

    /** SPEC-0093 AC-7: a GTD market order expires with its client order (OrderPlaceCmd has no expire time). */
    @Test
    void goodTillDateTakesClientExpireTime() {
        Instant clientExpiry = ny("2026-12-10T17:00");
        OrderTaskContext context = place(client.toBuilder().expireTime(clientExpiry).build(),
                org.example.common.model.cmd.TimeInForce.GOOD_TILL_DATE);

        assertTrue(task.execute(context).isSuccess(), context.getErrorMessage());

        assertEquals(TimeInForce.GOOD_TILL_DATE, context.getOrder().getTimeInForce());
        assertEquals(clientExpiry, context.getOrder().getExpireTime());
    }

    /** SPEC-0089 AC-6: without its own time in force, a market order inherits the client's. */
    @Test
    void withoutTimeInForceInheritsClientTimeInForceAndExpireTime() {
        Instant clientExpiry = ny("2026-12-10T17:00");
        OrderTaskContext context = place(client.toBuilder().timeInForce(TimeInForce.GOOD_TILL_DATE)
                .expireTime(clientExpiry).build(), null);

        assertTrue(task.execute(context).isSuccess(), context.getErrorMessage());

        assertEquals(TimeInForce.GOOD_TILL_DATE, context.getOrder().getTimeInForce());
        assertEquals(clientExpiry, context.getOrder().getExpireTime());
    }

    /**
     * SPEC-0093 AC-7: a client order whose expire time is at or before the placement's received time
     * (due, not yet expired by the poll) gives a market order that would expire at once: refused.
     */
    @Test
    void refusesWhenClientExpireTimeHasPassed() {
        for (org.example.common.model.cmd.TimeInForce tif : new org.example.common.model.cmd.TimeInForce[] {
                null, org.example.common.model.cmd.TimeInForce.DAY, org.example.common.model.cmd.TimeInForce.GOOD_TILL_DATE}) {
            OrderTaskContext context = place(client.toBuilder().expireTime(RECEIVED).build(), tif);

            assertTrue(task.execute(context).isFailed(), String.valueOf(tif));

            assertTrue(!context.isValidationPassed(), String.valueOf(tif));
            assertTrue(context.getErrorMessage().contains("expireTime"), context.getErrorMessage());
        }
    }

    /** SPEC-0087 AC-2: a market order gets a ULID id and still names its client order. */
    @Test
    void marketOrderIdIsUlid() {
        when(orders.countByParentOrderId("C")).thenReturn(0L);
        OrderTaskContext context = context(new OrderPlaceCmd().orderId("C").orderQty(new BigDecimal("100")));

        assertTrue(task.execute(context).isSuccess());

        Order market = context.getOrder();
        assertTrue(OrderIds.ULID.matcher(market.getOrderId()).matches(), market.getOrderId());
        assertEquals("C", market.getParentOrderId());
        assertEquals("C", market.getRootOrderId());
    }
}
