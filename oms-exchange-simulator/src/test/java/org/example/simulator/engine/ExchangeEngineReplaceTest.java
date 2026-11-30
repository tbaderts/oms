package org.example.simulator.engine;

import static org.example.simulator.engine.TestOrders.limit;
import static org.example.simulator.engine.TestOrders.market;
import static org.example.simulator.engine.TestOrders.update;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.example.common.model.msg.CancelState;
import org.example.common.model.msg.OrderMessage;
import org.example.common.model.msg.Side;
import org.example.common.model.msg.State;
import org.example.simulator.config.SimulatorProperties;
import org.example.simulator.engine.RecordingSink.Sent;
import org.example.simulator.marketdata.ReferencePrices;
import org.example.simulator.metrics.SimulatorMetrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0023 AC-10: the venue answers a replace request (cancelState PMOD with pending values). */
class ExchangeEngineReplaceTest {

    private final RecordingSink sink = new RecordingSink();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private ExchangeEngine engine;

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.shutdown();
        }
    }

    @Test
    void confirmsAPendingQuantityAtLeastFilled() {
        engine = engine(1, Duration.ZERO);
        OrderMessage resting = limit("O1", Side.BUY, "100", "165.00");
        engine.onOrderMessage(resting);
        OrderMessage live = update(resting, State.LIVE, null);
        engine.onOrderMessage(live);

        engine.onOrderMessage(replaceRequest(live, "80", "166.00"));
        engine.flush();

        assertEquals(List.of("ACCEPT", "REPLACE"), sink.types());
        Sent replace = sink.sent().getLast();
        assertEquals("O1", replace.orderId());
        assertEquals("O1-REPL-3", replace.commandId(), "derived from the request's event");
        assertEquals(new Cause("O1", "O1", 3L), replace.cause(), "answers the request");
        assertEquals(1.0, meterRegistry.counter("simulator.replaces").count());
    }

    @Test
    void refusesAQuantityBelowFilled() {
        engine = engine(1, Duration.ZERO);
        OrderMessage order = market("O1", Side.BUY, "100");
        engine.onOrderMessage(order); // fills 100 at once: nothing open

        engine.onOrderMessage(replaceRequest(update(order, State.LIVE, null), "50", null));
        engine.flush();

        assertEquals(List.of("ACCEPT", "FILL", "CANCEL_REJECT"), sink.types());
        assertEquals("Too late to replace", sink.sent().getLast().text());
    }

    /** Still open, but the pending quantity is below what has already filled. */
    @Test
    void refusesAPendingQuantityBelowFilledWhileOpen() throws Exception {
        engine = engine(4, Duration.ofMillis(300));
        OrderMessage order = market("O1", Side.BUY, "100");
        engine.onOrderMessage(order);
        awaitTypes(List.of("ACCEPT", "FILL")); // 25 filled, 75 open

        engine.onOrderMessage(replaceRequest(update(order, State.LIVE, null), "20", null));
        long deadline = System.currentTimeMillis() + 5_000;
        while (sink.sent().size() < 3 && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }

        List<Sent> sent = sink.sent();
        assertEquals("CANCEL_REJECT", sent.get(2).type(), sink.types().toString());
        assertEquals("Too late to replace", sent.get(2).text());
    }

    @Test
    void priceOnlyReplaceIsConfirmed() {
        engine = engine(1, Duration.ZERO);
        OrderMessage resting = limit("O1", Side.BUY, "100", "165.00");
        engine.onOrderMessage(resting);

        engine.onOrderMessage(replaceRequest(update(resting, State.LIVE, null), null, "166.00"));
        engine.onOrderMessage(update(update(resting, State.LIVE, CancelState.PMOD), State.LIVE, null)); // replaced
        engine.flush();

        assertEquals(List.of("ACCEPT", "REPLACE"), sink.types(), "a later message without PMOD is no new request");
    }

    /** Fills scheduled before the replace never trade beyond the new leaves quantity. */
    @Test
    void laterFillsStayWithinTheReplacedQuantity() throws Exception {
        engine = engine(4, Duration.ofMillis(300));
        OrderMessage order = market("O1", Side.BUY, "100");
        engine.onOrderMessage(order);
        awaitTypes(List.of("ACCEPT", "FILL")); // 25 filled, 75 scheduled

        engine.onOrderMessage(replaceRequest(update(order, State.LIVE, null), "40", null));
        Thread.sleep(1_500);

        BigDecimal filled = sink.sent().stream().filter(s -> s.type().equals("FILL"))
                .map(Sent::lastQty).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, new BigDecimal("40").compareTo(filled), sink.types().toString());
        assertEquals("REPLACE", sink.sent().get(2).type());
    }

    private static OrderMessage replaceRequest(OrderMessage current, String qty, String price) {
        OrderMessage request = update(current, State.LIVE, CancelState.PMOD);
        request.setPendingOrderQty(qty != null ? new BigDecimal(qty).setScale(FillSlicer.QUANTITY_SCALE) : null);
        request.setPendingPrice(price != null ? new BigDecimal(price).setScale(FillSlicer.QUANTITY_SCALE) : null);
        return request;
    }

    private ExchangeEngine engine(int slices, Duration delay) {
        SimulatorProperties properties = TestProperties.aapl170(slices, delay, 100_000);
        return new ExchangeEngine(
                new OrderEvaluator(properties, ReferencePrices.fixed(properties.referencePrices())),
                properties, sink, new SimulatorMetrics(meterRegistry));
    }

    private void awaitTypes(List<String> expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline && !sink.types().equals(expected)) {
            Thread.sleep(10);
        }
        assertEquals(expected, sink.types());
    }
}
