package org.example.simulator.engine;

import static org.example.simulator.engine.TestOrders.market;
import static org.example.simulator.engine.TestOrders.update;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.example.common.model.msg.CancelState;
import org.example.common.model.msg.OrderMessage;
import org.example.common.model.msg.Side;
import org.example.common.model.msg.State;
import org.example.simulator.config.SimulatorProperties;
import org.example.simulator.config.SimulatorProperties.RandomFills;
import org.example.simulator.engine.RecordingSink.Sent;
import org.example.simulator.marketdata.ReferencePrices;
import org.example.simulator.metrics.SimulatorMetrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0124: the engine trades the random fill model's plans. */
class ExchangeEngineRandomFillTest {

    private static final BigDecimal ROUND_LOT = new BigDecimal("100");

    private final List<ExchangeEngine> engines = new ArrayList<>();

    @AfterEach
    void tearDown() {
        engines.forEach(ExchangeEngine::shutdown);
    }

    // AC-1
    @Test
    void marketOrderFillsCompletelyInRoundLots() {
        RecordingSink sink = new RecordingSink();
        ExchangeEngine engine = engine(new RandomFills(6, 100, Duration.ZERO, Duration.ZERO, 2, 21L), sink);

        for (int i = 0; i < 30; i++) {
            engine.onOrderMessage(market("O" + i, Side.BUY, "1000"));
        }
        engine.flush();

        for (int i = 0; i < 30; i++) {
            String orderId = "O" + i;
            List<Sent> fills = fills(sink, orderId);
            assertTrue(fills.size() >= 1 && fills.size() <= 6, orderId + ": " + fills.size());
            for (Sent fill : fills.subList(0, fills.size() - 1)) {
                assertEquals(0, fill.lastQty().remainder(ROUND_LOT).signum(), orderId + ": " + fill.lastQty());
            }
            assertEquals(0, new BigDecimal("1000").compareTo(total(fills)), orderId);
        }
        List<BigDecimal> leaves = sink.fillLeaves();
        List<Sent> allFills = sink.sent().stream().filter(s -> s.type().equals("FILL")).toList();
        for (int i = 0; i < allFills.size(); i++) {
            boolean lastOfOrder = i == allFills.size() - 1 || !allFills.get(i + 1).orderId().equals(allFills.get(i).orderId());
            assertEquals(lastOfOrder, leaves.get(i).signum() == 0, "leaves " + leaves.get(i) + " on fill " + i);
        }
        assertTrue(allFills.size() > 30, "some orders filled in several executions: " + allFills.size());
    }

    // AC-5
    @Test
    void gapsBetweenFillsAreWithinTheConfiguredDelays() throws Exception {
        RecordingSink sink = new RecordingSink();
        ExchangeEngine engine = engine(new RandomFills(10, 100, Duration.ofMillis(100), Duration.ofMillis(400), 2, 8L), sink);

        engine.onOrderMessage(market("O1", Side.BUY, "1000"));
        await(() -> total(fills(sink, "O1")).compareTo(new BigDecimal("1000")) == 0);

        List<Long> times = sink.fillNanos();
        assertTrue(times.size() >= 3, "seed 8 should plan several fills, got " + times.size());
        for (int i = 1; i < times.size(); i++) {
            long gapMillis = (times.get(i) - times.get(i - 1)) / 1_000_000;
            assertTrue(gapMillis >= 100, "gap " + gapMillis + " ms below the minimum");
            assertTrue(gapMillis <= 400 + 200, "gap " + gapMillis + " ms above the maximum");
        }
    }

    // AC-6
    @Test
    void sameSeedSameFills() {
        RandomFills settings = new RandomFills(6, 100, Duration.ZERO, Duration.ZERO, 3, 42L);
        RecordingSink first = new RecordingSink();
        RecordingSink second = new RecordingSink();
        ExchangeEngine one = engine(settings, first);
        ExchangeEngine two = engine(settings, second);

        for (int i = 0; i < 20; i++) {
            String qty = String.valueOf(100 * (i + 1) + (i % 3 == 0 ? 37 : 0));
            one.onOrderMessage(market("O" + i, i % 2 == 0 ? Side.BUY : Side.SELL, qty));
            two.onOrderMessage(market("O" + i, i % 2 == 0 ? Side.BUY : Side.SELL, qty));
        }
        one.flush();
        two.flush();

        assertEquals(qtyAndPx(first), qtyAndPx(second));
        assertTrue(qtyAndPx(first).size() > 20, "several orders had more than one fill");
    }

    // AC-7
    @Test
    void cancelMidPlanStopsFurtherFills() throws Exception {
        RecordingSink sink = new RecordingSink();
        ExchangeEngine engine = engine(new RandomFills(10, 100, Duration.ofMillis(300), Duration.ofMillis(300), 2, 8L), sink);
        OrderMessage order = market("O1", Side.BUY, "1000");

        engine.onOrderMessage(order);
        await(() -> sink.types().contains("FILL"));
        assertTrue(total(fills(sink, "O1")).compareTo(new BigDecimal("1000")) < 0, "seed 8 should not fill at once");
        engine.onOrderMessage(update(order, State.LIVE, CancelState.PCXL));
        engine.flush();
        Thread.sleep(1_200);

        List<String> types = sink.types();
        assertEquals("CANCEL", types.getLast(), types.toString());
        assertEquals(1, types.stream().filter("CANCEL"::equals).count());
        assertFalse(types.subList(types.indexOf("CANCEL"), types.size()).contains("FILL"), "no fill after the cancel");
    }

    // AC-7
    @Test
    void replaceMidPlanNeverOverfills() throws Exception {
        RecordingSink sink = new RecordingSink();
        ExchangeEngine engine = engine(new RandomFills(10, 100, Duration.ofMillis(300), Duration.ofMillis(300), 2, 8L), sink);
        OrderMessage order = market("O1", Side.BUY, "1000");

        engine.onOrderMessage(order);
        await(() -> sink.types().contains("FILL"));
        BigDecimal firstFill = total(fills(sink, "O1"));
        assertTrue(firstFill.compareTo(new BigDecimal("1000")) < 0, "seed 8 should not fill at once");
        BigDecimal newQty = firstFill.add(new BigDecimal("100"));
        OrderMessage replace = update(update(order, State.LIVE, null), State.LIVE, CancelState.PMOD);
        replace.setPendingOrderQty(newQty.setScale(FillSlicer.QUANTITY_SCALE));
        engine.onOrderMessage(replace);
        await(() -> total(fills(sink, "O1")).compareTo(newQty) >= 0);
        Thread.sleep(1_200);

        assertTrue(sink.types().contains("REPLACE"), sink.types().toString());
        assertEquals(0, newQty.compareTo(total(fills(sink, "O1"))), "fills total the replaced quantity, no more");
    }

    // ----------------------------------------------------------------------------------------

    private ExchangeEngine engine(RandomFills settings, RecordingSink sink) {
        SimulatorProperties properties = TestProperties.aapl170Random(settings);
        ExchangeEngine engine = new ExchangeEngine(
                new OrderEvaluator(properties, ReferencePrices.fixed(properties.referencePrices())),
                properties, sink, new SimulatorMetrics(new SimpleMeterRegistry()));
        engines.add(engine);
        return engine;
    }

    private static List<Sent> fills(RecordingSink sink, String orderId) {
        return sink.sent().stream().filter(s -> s.type().equals("FILL") && s.orderId().equals(orderId)).toList();
    }

    private static BigDecimal total(List<Sent> fills) {
        return fills.stream().map(Sent::lastQty).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static List<String> qtyAndPx(RecordingSink sink) {
        return sink.sent().stream()
                .filter(s -> s.type().equals("FILL"))
                .map(s -> s.orderId() + " " + s.lastQty().toPlainString() + " @ " + s.lastPx().toPlainString())
                .toList();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline && !condition.getAsBoolean()) {
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "condition not met within 10 s");
    }
}
