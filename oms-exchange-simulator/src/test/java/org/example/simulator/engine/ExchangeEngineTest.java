package org.example.simulator.engine;

import static org.example.simulator.engine.TestOrders.limit;
import static org.example.simulator.engine.TestOrders.market;
import static org.example.simulator.engine.TestOrders.order;
import static org.example.simulator.engine.TestOrders.update;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.example.common.model.msg.CancelState;
import org.example.common.model.msg.OrdType;
import org.example.common.model.msg.OrderMessage;
import org.example.common.model.msg.SecurityIDSource;
import org.example.common.model.msg.Side;
import org.example.common.model.msg.State;
import org.example.common.model.msg.TimeInForce;
import org.example.simulator.config.SimulatorProperties;
import org.example.simulator.marketdata.ReferencePrices;
import org.example.simulator.engine.RecordingSink.Sent;
import org.example.simulator.metrics.SimulatorMetrics;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ExchangeEngineTest {

    private final RecordingSink sink = new RecordingSink();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private ExchangeEngine engine;

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.shutdown();
        }
    }

    // AC-1
    @Test
    void marketOrder_singleSlice_acksThenFillsAtReference() {
        engine = engine(1, Duration.ZERO);

        engine.onOrderMessage(market("O1", Side.BUY, "100"));
        engine.flush();

        List<Sent> sent = sink.sent();
        assertEquals(List.of("ACCEPT", "FILL"), sink.types());
        assertQty("100", sent.get(1).lastQty());
        assertQty("170", sent.get(1).lastPx());
        assertEquals(ExecIds.of("O1", null, 1), sent.get(1).execId());
    }

    // SPEC-0069 AC-6: a fill carries the order's instrument, as a venue's execution report does
    @Test
    void fillCarriesTheOrdersInstrument() {
        engine = engine(2, Duration.ZERO);
        OrderMessage withIsin = market("O1", Side.BUY, "100");
        withIsin.setSecurityId("US0378331005");
        withIsin.setSecurityIDSource(SecurityIDSource.ISIN);

        engine.onOrderMessage(withIsin);
        engine.onOrderMessage(market("O2", Side.SELL, "10"));
        engine.flush();

        List<Sent> fills = sink.sent().stream().filter(s -> s.type().equals("FILL")).toList();
        assertEquals(
                List.of(new Instrument("AAPL", "US0378331005", SecurityIDSource.ISIN),
                        new Instrument("AAPL", "US0378331005", SecurityIDSource.ISIN),
                        new Instrument("AAPL", null, null),
                        new Instrument("AAPL", null, null)),
                fills.stream().map(Sent::instrument).toList());
    }

    // AC-2
    @Test
    void threeSlices_sendsThreeFillsWithDistinctExecIds() {
        engine = engine(3, Duration.ZERO);

        OrderMessage message = market("O1", Side.BUY, "100");
        Instant orderTime = Instant.parse("2026-12-02T09:30:00.123Z");
        message.setTransactTime(orderTime);
        engine.onOrderMessage(message);
        engine.flush();

        List<Sent> fills = sink.sent().stream().filter(s -> s.type().equals("FILL")).toList();
        assertEquals(List.of("ACCEPT", "FILL", "FILL", "FILL"), sink.types());
        List<String> execIds = fills.stream().map(Sent::execId).toList();
        // SPEC-0087 AC-5: compact ULIDs, free of the order id, one per fill, from the order's time
        assertEquals(List.of(ExecIds.of("O1", orderTime, 1), ExecIds.of("O1", orderTime, 2), ExecIds.of("O1", orderTime, 3)),
                execIds);
        assertEquals(3, execIds.stream().distinct().count());
        for (String execId : execIds) {
            assertTrue(ExecIdsTest.ULID_PATTERN.matcher(execId).matches(), execId);
            assertTrue(!execId.contains("O1"), execId);
        }
        assertEquals(List.of(qty("33"), qty("33"), qty("34")), fills.stream().map(Sent::lastQty).toList());
        // SPEC-0151 AC-3: one command id per fill
        assertEquals(execIds.stream().map(execId -> "FILL-" + execId).toList(), fills.stream().map(Sent::commandId).toList());
    }

    // AC-3
    @Test
    void nonMarketableLimit_isAckedAndRests() {
        engine = engine(1, Duration.ZERO);

        engine.onOrderMessage(limit("O1", Side.BUY, "100", "165.00"));
        engine.flush();

        assertEquals(List.of("ACCEPT"), sink.types());
    }

    // AC-4
    @Test
    void unknownSymbol_sendsRejectOnly() {
        engine = engine(1, Duration.ZERO);

        engine.onOrderMessage(order("O1", "ZZZZ", OrdType.MARKET, Side.BUY, "100", null, TimeInForce.DAY));
        engine.flush();

        assertEquals(List.of("REJECT"), sink.types());
        assertTrue(sink.sent().getFirst().text().contains("Unknown symbol ZZZZ"));
    }

    // AC-5
    @Test
    void invalidQty_sendsRejectOnly() {
        engine = engine(1, Duration.ZERO);

        engine.onOrderMessage(market("O1", Side.BUY, "0"));
        engine.onOrderMessage(market("O2", Side.BUY, null));
        engine.flush();

        assertEquals(List.of("REJECT", "REJECT"), sink.types());
    }

    // AC-6
    @Test
    void iocNotMarketable_acksThenCancels() {
        engine = engine(1, Duration.ZERO);

        engine.onOrderMessage(
                order("O1", "AAPL", OrdType.LIMIT, Side.BUY, "100", "165.00", TimeInForce.IMMEDIATE_OR_CANCEL));
        engine.flush();

        assertEquals(List.of("ACCEPT", "CANCEL"), sink.types());
    }

    // AC-6
    @Test
    void iocMarketable_fillsAndDoesNotCancel() {
        engine = engine(2, Duration.ZERO);

        engine.onOrderMessage(
                order("O1", "AAPL", OrdType.LIMIT, Side.BUY, "100", "171.00", TimeInForce.IMMEDIATE_OR_CANCEL));
        engine.flush();

        assertEquals(List.of("ACCEPT", "FILL", "FILL"), sink.types());
    }

    // AC-7
    @Test
    void cancelRequestForRestingOrder_sendsCancel() {
        engine = engine(1, Duration.ZERO);
        OrderMessage resting = limit("O1", Side.BUY, "100", "165.00");

        engine.onOrderMessage(resting);
        engine.onOrderMessage(update(resting, State.LIVE, null));
        engine.onOrderMessage(update(resting, State.LIVE, CancelState.PCXL));
        engine.flush();

        assertEquals(List.of("ACCEPT", "CANCEL"), sink.types());
    }

    // SPEC-0025 AC-5: the accept and fills answer the new order, the cancel answers the request.
    @Test
    void answersNameTheMessageTheyRespondTo() {
        engine = engine(2, Duration.ZERO);
        OrderMessage order = market("O1", Side.BUY, "100");
        order.setRootOrderId("ROOT-1");
        OrderMessage request = update(update(order, State.LIVE, null), State.LIVE, CancelState.PCXL);

        engine.onOrderMessage(order);
        engine.onOrderMessage(request);
        engine.flush();

        Cause newOrder = new Cause("ROOT-1", "O1", 1L);
        assertEquals(List.of("ACCEPT", "FILL", "FILL", "CANCEL_REJECT"), sink.types());
        assertEquals(List.of(newOrder, newOrder, newOrder, new Cause("ROOT-1", "O1", 3L)),
                sink.sent().stream().map(Sent::cause).toList());
    }

    // SPEC-0029 AC-6: once the OMS has finished the order (here: expired it), the venue stops working it.
    @Test
    void finalStateStopsTheOrder() throws Exception {
        engine = engine(4, Duration.ofMillis(300));
        OrderMessage order = market("O1", Side.BUY, "100");

        engine.onOrderMessage(order);
        awaitTypes(List.of("ACCEPT", "FILL"));
        engine.onOrderMessage(update(order, State.EXP, null));
        Thread.sleep(1_500);

        assertEquals(List.of("ACCEPT", "FILL"), sink.types(), "no fill after the order expired");
    }

    // AC-7, with fills racing the cancel (order-lifecycle.md §9.2)
    @Test
    void cancelRequestDuringSlicing_cancelsOnlyTheRemainder() throws Exception {
        engine = engine(4, Duration.ofMillis(300));
        OrderMessage order = market("O1", Side.BUY, "100");

        engine.onOrderMessage(order);
        awaitTypes(List.of("ACCEPT", "FILL"));
        engine.onOrderMessage(update(order, State.LIVE, CancelState.PCXL));
        Thread.sleep(1_500);

        assertEquals(List.of("ACCEPT", "FILL", "CANCEL"), sink.types());
    }

    @Test
    void cancelRequestAfterFullFill_sendsCancelReject() {
        engine = engine(1, Duration.ZERO);
        OrderMessage order = market("O1", Side.BUY, "100");

        engine.onOrderMessage(order);
        engine.onOrderMessage(update(order, State.LIVE, CancelState.PCXL));
        engine.flush();

        assertEquals(List.of("ACCEPT", "FILL", "CANCEL_REJECT"), sink.types());
        assertEquals("Too late to cancel", sink.sent().getLast().text());
    }

    // AC-8
    @Test
    void cancelRequestForUnknownOrder_sendsCancelReject() {
        engine = engine(1, Duration.ZERO);

        engine.onOrderMessage(update(limit("O9", Side.BUY, "100", "165.00"), State.LIVE, CancelState.PCXL));
        engine.flush();

        assertEquals(List.of("CANCEL_REJECT"), sink.types());
        assertEquals("Unknown order", sink.sent().getFirst().text());
    }

    @Test
    void secondCancelRequest_afterACancelReject_isAnsweredAgain() {
        engine = engine(1, Duration.ZERO);
        OrderMessage unknown = update(limit("O9", Side.BUY, "100", "165.00"), State.LIVE, CancelState.PCXL);

        engine.onOrderMessage(unknown);
        engine.onOrderMessage(update(unknown, State.LIVE, CancelState.REJ));
        engine.onOrderMessage(update(unknown, State.LIVE, CancelState.PCXL));
        engine.flush();

        assertEquals(List.of("CANCEL_REJECT", "CANCEL_REJECT"), sink.types());
    }

    // AC-10
    @Test
    void redeliveredUnack_andOmsOwnUpdates_sendNothing() {
        engine = engine(1, Duration.ZERO);
        OrderMessage order = market("O1", Side.BUY, "100");
        OrderMessage resting = limit("O2", Side.BUY, "100", "165.00");

        engine.onOrderMessage(order);
        engine.onOrderMessage(resting);
        engine.flush();
        List<String> before = sink.types();

        engine.onOrderMessage(order); // redelivered NewOrderSingle
        engine.onOrderMessage(update(order, State.LIVE, null)); // OMS echo of the ack
        engine.onOrderMessage(update(order, State.FILLED, null)); // OMS echo of the fill
        engine.onOrderMessage(resting);
        engine.onOrderMessage(update(resting, State.LIVE, CancelState.PCXL));
        engine.onOrderMessage(update(resting, State.LIVE, CancelState.PCXL)); // redelivered request
        engine.onOrderMessage(update(resting, State.CXL, CancelState.CXL)); // OMS echo of the cancel
        engine.flush();

        List<String> after = sink.types();
        assertEquals(before.size() + 1, after.size(), "only the first cancel request is answered: " + after);
        assertEquals("CANCEL", after.getLast());
    }

    // AC-10: an answer's commandId is derived from the OMS event it answers, so a replayed event
    // yields the same id (oms-core refuses it as a duplicate) and a new event a new one.
    @Test
    void commandIdsAreDeterministicPerAnswer() {
        engine = engine(1, Duration.ZERO);
        OrderMessage resting = limit("O2", Side.BUY, "100", "165.00");
        OrderMessage cancelRequest = update(update(resting, State.LIVE, null), State.LIVE, CancelState.PCXL);
        OrderMessage unknownRequest = update(limit("O9", Side.BUY, "1", "165.00"), State.LIVE, CancelState.PCXL);
        unknownRequest.setEventId(7L);

        engine.onOrderMessage(order("O3", "ZZZZ", OrdType.MARKET, Side.BUY, "100", null, TimeInForce.DAY));
        engine.onOrderMessage(order("O1", "AAPL", OrdType.LIMIT, Side.BUY, "100", "165.00", TimeInForce.IMMEDIATE_OR_CANCEL));
        engine.onOrderMessage(resting);
        engine.onOrderMessage(cancelRequest);
        engine.onOrderMessage(unknownRequest);
        engine.flush();

        assertEquals(
                List.of("O3-REJ-1", "O1-ACK-1", "O1-CXL-1", "O2-ACK-1", "O2-CXL-3", "O9-CXLREJ-7"),
                sink.sent().stream().map(Sent::commandId).filter(java.util.Objects::nonNull).toList());

        // A restarted venue answering the same request produces the same id.
        engine.shutdown();
        RecordingSink restartedSink = new RecordingSink();
        SimulatorProperties properties = properties(1, Duration.ZERO);
        engine = new ExchangeEngine(evaluator(properties), properties, restartedSink, new SimulatorMetrics(meterRegistry));
        engine.onOrderMessage(unknownRequest);
        engine.onOrderMessage(resting);
        engine.flush();
        assertEquals(List.of("O9-CXLREJ-7", "O2-ACK-1"), restartedSink.sent().stream().map(Sent::commandId).toList());
    }

    // SPEC-0151 AC-1: a replayed new order yields the accept oms-core has already applied
    @Test
    void acceptCarriesAnIdDerivedFromTheOrderEvent() {
        OrderMessage order = market("O1", Side.BUY, "100");

        assertEquals("O1-ACK-1", answer("ACCEPT", order).commandId());
        assertEquals("O1-ACK-1", answer("ACCEPT", order).commandId());
    }

    // SPEC-0151 AC-2
    @Test
    void acceptIdsDifferPerOrderAndPerEvent() {
        OrderMessage laterEvent = market("O1", Side.BUY, "100");
        laterEvent.setEventId(4L);

        assertEquals(
                List.of("O1-ACK-1", "O2-ACK-1", "O1-ACK-4"),
                List.of(answer("ACCEPT", market("O1", Side.BUY, "100")).commandId(),
                        answer("ACCEPT", market("O2", Side.BUY, "100")).commandId(),
                        answer("ACCEPT", laterEvent).commandId()));
    }

    // SPEC-0151 AC-3: a replayed new order repeats the fill's command id with its execId
    @Test
    void fillCarriesAnIdDerivedFromItsExecId() {
        OrderMessage order = market("O1", Side.BUY, "100");

        Sent fill = answer("FILL", order);

        assertEquals("FILL-" + ExecIds.of("O1", null, 1), fill.commandId());
        assertEquals(fill.commandId(), answer("FILL", order).commandId());
    }

    // SPEC-0151 AC-4: the longest ids still fit the shortest limit commandId ever had
    @Test
    void derivedIdsFitTheCommandIdLimit() {
        OrderMessage order = market("x".repeat(36), Side.BUY, "100");
        order.setEventId(Long.MAX_VALUE);

        for (String type : List.of("ACCEPT", "FILL")) {
            String commandId = answer(type, order).commandId();
            assertTrue(commandId.length() <= 64, commandId);
        }
    }

    // SPEC-0151 AC-5: without an event id there is nothing to derive from; the header gets a UUID
    @Test
    void acceptWithoutAnEventIdHasNoDerivedId() {
        OrderMessage order = market("O1", Side.BUY, "100");
        order.setEventId(null);

        assertNull(answer("ACCEPT", order).commandId());
    }

    // Bounded memory: the oldest orders are forgotten beyond the window, recent ones are not, so a
    // replayed NewOrderSingle within the window is still recognised.
    @Test
    void orderStateIsBounded_oldestForgottenRecentKept() {
        maxTrackedOrders = 2;
        engine = engine(1, Duration.ZERO);
        OrderMessage oldest = limit("O1", Side.BUY, "100", "165.00");
        OrderMessage recent = limit("O3", Side.BUY, "100", "165.00");

        engine.onOrderMessage(oldest);
        engine.onOrderMessage(limit("O2", Side.BUY, "100", "165.00"));
        engine.onOrderMessage(recent);
        engine.onOrderMessage(recent); // replay within the window: ignored
        engine.onOrderMessage(update(oldest, State.LIVE, CancelState.PCXL));
        engine.flush();

        assertEquals(List.of("ACCEPT", "ACCEPT", "ACCEPT", "CANCEL_REJECT"), sink.types());
        assertEquals("Unknown order", sink.sent().getLast().text());
    }

    // AC-12
    @Test
    void logsIncludeOrderId() {
        engine = engine(1, Duration.ZERO);
        Logger logger = (Logger) LoggerFactory.getLogger(ExchangeEngine.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            engine.onOrderMessage(market("O-LOG", Side.BUY, "100"));
            engine.flush();
        } finally {
            logger.detachAppender(appender);
        }

        assertTrue(!appender.list.isEmpty(), "the engine should log what it does");
        assertTrue(
                appender.list.stream().allMatch(event -> "O-LOG".equals(event.getMDCPropertyMap().get("orderId"))),
                "every engine log line carries the orderId in the MDC");
    }

    // AC-12
    @Test
    void countsEveryAnswerByKind() {
        engine = engine(2, Duration.ZERO);
        OrderMessage resting = limit("O2", Side.BUY, "100", "165.00");

        engine.onOrderMessage(market("O1", Side.BUY, "100"));
        engine.onOrderMessage(order("O3", "ZZZZ", OrdType.MARKET, Side.BUY, "100", null, TimeInForce.DAY));
        engine.onOrderMessage(resting);
        engine.onOrderMessage(update(resting, State.LIVE, CancelState.PCXL));
        engine.onOrderMessage(update(limit("O9", Side.BUY, "1", "165.00"), State.LIVE, CancelState.PCXL));
        engine.flush();

        assertEquals(3.0, meterRegistry.counter("simulator.orders.received").count());
        assertEquals(2.0, meterRegistry.counter("simulator.acks").count());
        assertEquals(2.0, meterRegistry.counter("simulator.executions").count());
        assertEquals(1.0, meterRegistry.counter("simulator.rejects").count());
        assertEquals(1.0, meterRegistry.counter("simulator.cancels").count());
        assertEquals(1.0, meterRegistry.counter("simulator.cancel.rejects").count());
    }

    // ----------------------------------------------------------------------------------------

    private ExchangeEngine engine(int slices, Duration delay) {
        SimulatorProperties properties = properties(slices, delay);
        return new ExchangeEngine(evaluator(properties), properties, sink, new SimulatorMetrics(meterRegistry));
    }

    private int maxTrackedOrders = 100_000;

    /** The first answer of {@code type} that a venue started just now gives to {@code message}. */
    private Sent answer(String type, OrderMessage message) {
        RecordingSink freshSink = new RecordingSink();
        SimulatorProperties properties = properties(1, Duration.ZERO);
        ExchangeEngine fresh = new ExchangeEngine(evaluator(properties), properties, freshSink, new SimulatorMetrics(meterRegistry));
        try {
            fresh.onOrderMessage(message);
            fresh.flush();
        } finally {
            fresh.shutdown();
        }
        return freshSink.sent().stream().filter(s -> s.type().equals(type)).findFirst().orElseThrow();
    }

    private SimulatorProperties properties(int slices, Duration delay) {
        return TestProperties.aapl170(slices, delay, maxTrackedOrders);
    }

    private static OrderEvaluator evaluator(SimulatorProperties properties) {
        return new OrderEvaluator(properties, ReferencePrices.fixed(properties.referencePrices()));
    }

    private void awaitTypes(List<String> expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline && !sink.types().equals(expected)) {
            Thread.sleep(10);
        }
        assertEquals(expected, sink.types());
    }

    private static BigDecimal qty(String value) {
        return new BigDecimal(value).setScale(FillSlicer.QUANTITY_SCALE);
    }

    private static void assertQty(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> expected + " vs " + actual);
    }
}
