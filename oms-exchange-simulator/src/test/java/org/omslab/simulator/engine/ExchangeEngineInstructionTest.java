package org.omslab.simulator.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.omslab.simulator.engine.TestOrders.limit;
import static org.omslab.simulator.engine.TestOrders.market;
import static org.omslab.simulator.engine.TestOrders.order;
import static org.omslab.simulator.engine.TestOrders.update;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.msg.CancelState;
import org.omslab.common.model.msg.OrdType;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.common.model.msg.Side;
import org.omslab.common.model.msg.State;
import org.omslab.common.model.msg.TimeInForce;
import org.omslab.common.model.simulator.VenueInstruction;
import org.omslab.simulator.config.SimulatorProperties;
import org.omslab.simulator.engine.RecordingSink.Sent;
import org.omslab.simulator.marketdata.ReferencePrices;
import org.omslab.simulator.metrics.SimulatorMetrics;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0200: what the venue does with an order that it has an instruction for. AAPL is at 170.00. */
class ExchangeEngineInstructionTest {

    private final RecordingSink sink = new RecordingSink();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final SimulatorProperties properties = TestProperties.aapl170(3, Duration.ZERO, 100_000);
    private final ExchangeEngine engine = new ExchangeEngine(
            new OrderEvaluator(properties, ReferencePrices.fixed(properties.referencePrices())),
            properties,
            sink,
            new SimulatorMetrics(meterRegistry));

    @AfterEach
    void tearDown() {
        engine.shutdown();
    }

    // AC-1
    @Test
    void rejectsWithTheInstructedReason() {
        engine.instruct(instruction("C1").rejectReason("no capacity"));

        receive(named(market("O1", Side.BUY, "300"), "C1"));

        assertEquals(List.of("REJECT"), sink.types());
        assertEquals("no capacity", sink.sent().getFirst().text());
        assertEquals("O1-REJ-1", sink.sent().getFirst().commandId());
    }

    @Test
    void theVenuesOwnReasonComesFirst() {
        engine.instruct(instruction("C1").rejectReason("no capacity"));

        receive(named(order("O1", "ZZZZ", OrdType.MARKET, Side.BUY, "300", null, TimeInForce.DAY), "C1"));

        assertEquals("Unknown symbol ZZZZ", sink.sent().getFirst().text());
    }

    // AC-5
    @Test
    void anotherOrderOrSessionIsUnaffected() {
        engine.instruct(instruction("C1").rejectReason("no capacity"));
        OrderMessage otherSession = named(market("O2", Side.BUY, "300"), "C1");
        otherSession.setSessionId("S2");

        receive(named(market("O1", Side.BUY, "300"), "C2"), otherSession, market("O3", Side.BUY, "300"));

        assertFalse(sink.types().contains("REJECT"), () -> sink.types().toString());
        assertEquals(1, engine.pendingInstructions().size(), "the instruction still waits for its order");
    }

    // AC-5
    @Test
    void aRedeliveredOrderIsNotAnsweredAgain() {
        engine.instruct(instruction("C1").rejectReason("no capacity"));
        OrderMessage order = named(market("O1", Side.BUY, "300"), "C1");

        receive(order, order);

        assertEquals(List.of("REJECT"), sink.types());
        assertEquals(List.of(), engine.pendingInstructions(), "used once");
    }

    // AC-6
    @Test
    void refusesAnInstructionForAReceivedOrder() {
        receive(named(limit("O1", Side.BUY, "300", "165.00"), "C1"));

        assertFalse(engine.instruct(instruction("C1").rejectReason("too late")));

        assertEquals(List.of(), engine.pendingInstructions());
        assertEquals(List.of("ACCEPT"), sink.types());
        assertTrue(engine.instruct(instruction("C2").rejectReason("in time")));
    }

    @Test
    void aSecondInstructionReplacesTheFirst() {
        engine.instruct(instruction("C1").rejectReason("first"));
        engine.instruct(instruction("C1").rejectReason("second"));

        receive(named(market("O1", Side.BUY, "300"), "C1"));

        assertEquals("second", sink.sent().getFirst().text());
    }

    @Test
    void dropsTheOldestUnusedInstructionBeyondTheLimit() {
        IntStream.rangeClosed(0, PendingInstructions.LIMIT).forEach(i -> engine.instruct(instruction("C" + i).rejectReason("r")));

        List<VenueInstruction> pending = engine.pendingInstructions();

        assertEquals(PendingInstructions.LIMIT, pending.size());
        assertEquals("C1", pending.getFirst().getClOrdId());
    }

    /** A caller who gave up was told that the call failed, so the instruction must not be stored later. */
    @Test
    void anInstructionWhoseCallerGaveUpHasNoEffect() throws Exception {
        CountDownLatch busy = new CountDownLatch(1);
        CountDownLatch free = new CountDownLatch(1);
        ReferencePrices slow = symbol -> {
            busy.countDown();
            awaitUninterrupted(free);
            return Optional.of(new BigDecimal("170.00"));
        };
        ExchangeEngine blocked = new ExchangeEngine(new OrderEvaluator(properties, slow), properties, sink, new SimulatorMetrics(meterRegistry));
        try {
            blocked.onOrderMessage(market("O1", Side.BUY, "300"));
            assertTrue(busy.await(5, TimeUnit.SECONDS));
            AtomicReference<Exception> failure = new AtomicReference<>();
            Thread caller = new Thread(() -> {
                try {
                    blocked.instruct(instruction("C1").rejectReason("no capacity"));
                } catch (IllegalStateException e) {
                    failure.set(e);
                }
            });
            caller.start();
            caller.interrupt();
            caller.join(5_000);
            free.countDown();

            assertNotNull(failure.get(), "the caller was told that it failed");
            assertEquals(List.of(), blocked.pendingInstructions());
        } finally {
            free.countDown();
            blocked.shutdown();
        }
    }

    // AC-8
    @Test
    void countsAndLogsAUsedInstruction() {
        Logger logger = (Logger) LoggerFactory.getLogger(ExchangeEngine.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            engine.instruct(instruction("C1").rejectReason("no capacity"));
            receive(named(market("O1", Side.BUY, "300"), "C1"), market("O2", Side.BUY, "300"));
        } finally {
            logger.detachAppender(appender);
        }

        assertEquals(1, meterRegistry.counter("simulator.instructions.used").count());
        List<ILoggingEvent> lines = appender.list.stream().filter(e -> e.getFormattedMessage().contains("nstruction")).toList();
        assertEquals(1, lines.size());
        assertEquals("O1", lines.getFirst().getMDCPropertyMap().get("orderId"));
    }

    // AC-2
    @Test
    void fillsOnlyTheInstructedQuantity() {
        engine.instruct(instruction("C1").fillQty(new BigDecimal("100")));
        OrderMessage order = named(market("O1", Side.BUY, "300"), "C1");

        receive(order);

        assertEquals(List.of("ACCEPT", "FILL"), sink.types());
        assertQty("100", sent("FILL").getFirst().lastQty());
        assertQty("170", sent("FILL").getFirst().lastPx());
        assertQty("200", sink.fillLeaves().getFirst());

        receive(update(order, State.LIVE, CancelState.PCXL));

        assertEquals(List.of("ACCEPT", "FILL", "CANCEL"), sink.types());
    }

    @Test
    void fillQtyZeroLeavesTheOrderOpen() {
        engine.instruct(instruction("C1").fillQty(BigDecimal.ZERO));
        OrderMessage order = named(market("O1", Side.BUY, "300"), "C1");

        receive(order, update(order, State.LIVE, CancelState.PCXL));

        assertEquals(List.of("ACCEPT", "CANCEL"), sink.types());
    }

    @Test
    void moreThanTheOrderFillsItCompletely() {
        engine.instruct(instruction("C1").fillQty(new BigDecimal("500")).cancelRest(true));

        receive(named(market("O1", Side.BUY, "300"), "C1"));

        assertEquals(List.of("ACCEPT", "FILL"), sink.types());
        assertQty("300", sent("FILL").getFirst().lastQty());
    }

    // AC-3
    @Test
    void cancelsTheRest() {
        engine.instruct(instruction("C1").fillQty(new BigDecimal("100")).cancelRest(true));
        OrderMessage order = named(market("O1", Side.BUY, "300"), "C1");

        receive(order);

        assertEquals(List.of("ACCEPT", "FILL", "CANCEL"), sink.types());
        assertEquals("O1-CXL-1", sent("CANCEL").getFirst().commandId());

        receive(update(order, State.LIVE, CancelState.PCXL));

        assertEquals("Too late to cancel", sent("CANCEL_REJECT").getFirst().text());
    }

    @Test
    void immediateOrCancelKeepsNothingOpen() {
        engine.instruct(instruction("C1").fillQty(new BigDecimal("100")));

        receive(named(order("O1", "AAPL", OrdType.MARKET, Side.BUY, "300", null, TimeInForce.IMMEDIATE_OR_CANCEL), "C1"));

        assertEquals(List.of("ACCEPT", "FILL", "CANCEL"), sink.types());
    }

    @Test
    void aLimitOrderThatCannotTradeGetsNoFill() {
        engine.instruct(instruction("C1").fillQty(new BigDecimal("100")));
        engine.instruct(instruction("C2").fillQty(new BigDecimal("100")).cancelRest(true));

        receive(named(limit("O1", Side.BUY, "300", "165.00"), "C1"), named(limit("O2", Side.BUY, "300", "165.00"), "C2"));

        assertEquals(List.of("ACCEPT", "ACCEPT", "CANCEL"), sink.types());
        assertEquals("O2", sent("CANCEL").getFirst().orderId());
    }

    // AC-4
    @Test
    void answersOnlyAfterTheDelay() throws Exception {
        engine.instruct(instruction("C1").delayMs(300L));
        long started = System.nanoTime();

        receive(named(market("O1", Side.BUY, "300"), "C1"));
        while (sink.types().isEmpty() && System.nanoTime() - started < 5_000_000_000L) {
            Thread.sleep(1);
        }

        long firstAnswer = System.nanoTime() - started;
        assertTrue(firstAnswer >= 300_000_000L, () -> "the first answer, the accept, came after " + firstAnswer + " ns");
        awaitTypes("ACCEPT", "FILL", "FILL", "FILL");
    }

    // AC-4
    @Test
    void otherOrdersDoNotWait() {
        engine.instruct(instruction("C1").delayMs(60_000L));

        receive(named(market("O1", Side.BUY, "300"), "C1"), market("O2", Side.BUY, "300"));

        assertEquals(List.of("ACCEPT", "FILL", "FILL", "FILL"), sink.types());
        assertTrue(sink.sent().stream().allMatch(s -> s.orderId().equals("O2")));
    }

    // AC-4
    @Test
    void aFinishedOrderIsNeverAnswered() throws Exception {
        engine.instruct(instruction("C1").delayMs(200L).rejectReason("no capacity"));
        OrderMessage order = named(market("O1", Side.BUY, "300"), "C1");

        receive(order, update(order, State.EXP, null));
        Thread.sleep(400);
        engine.flush();

        assertEquals(List.of(), sink.types());
    }

    /** The cancel of a client order reaches its market order before the venue has accepted that. */
    @Test
    void aCancelRequestDuringTheDelayIsAnsweredAfterTheAccept() throws Exception {
        engine.instruct(instruction("C1").delayMs(200L).fillQty(new BigDecimal("100")));
        OrderMessage order = named(market("O1", Side.BUY, "300"), "C1");
        OrderMessage cancelRequest = update(order, State.UNACK, CancelState.PCXL);

        receive(order, cancelRequest, cancelRequest);

        assertEquals(List.of(), sink.types());
        awaitTypes("ACCEPT", "FILL", "CANCEL");
        assertEquals("O1-CXL-2", sent("CANCEL").getFirst().commandId());
    }

    // AC-5
    @Test
    void anOrderRedeliveredDuringTheDelayIsAnsweredOnce() throws Exception {
        engine.instruct(instruction("C1").delayMs(200L).rejectReason("no capacity"));
        OrderMessage order = named(market("O1", Side.BUY, "300"), "C1");

        receive(order, order);
        awaitTypes("REJECT");
        Thread.sleep(300);
        receive(order);

        assertEquals(List.of("REJECT"), sink.types());
    }

    // ----------------------------------------------------------------------------------------

    private static VenueInstruction instruction(String clOrdId) {
        return new VenueInstruction("S1", clOrdId);
    }

    /** The order under the name that its client gave it, in session S1. */
    private static OrderMessage named(OrderMessage order, String clOrdId) {
        order.setSessionId("S1");
        order.setClOrdId(clOrdId);
        return order;
    }

    private void receive(OrderMessage... messages) {
        for (OrderMessage message : messages) {
            engine.onOrderMessage(message);
        }
        engine.flush();
    }

    private static void awaitUninterrupted(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void awaitTypes(String... expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline && !sink.types().equals(List.of(expected))) {
            Thread.sleep(10);
        }
        assertEquals(List.of(expected), sink.types());
    }

    private List<Sent> sent(String type) {
        return sink.sent().stream().filter(s -> s.type().equals(type)).toList();
    }

    private static void assertQty(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> expected + " vs " + actual);
    }
}
