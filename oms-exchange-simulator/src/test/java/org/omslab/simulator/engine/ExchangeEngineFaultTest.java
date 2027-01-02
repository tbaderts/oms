package org.omslab.simulator.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.omslab.simulator.engine.TestOrders.limit;
import static org.omslab.simulator.engine.TestOrders.market;
import static org.omslab.simulator.engine.TestOrders.update;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.omslab.common.model.msg.CancelState;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.common.model.msg.Side;
import org.omslab.common.model.msg.State;
import org.omslab.common.model.simulator.VenueInstruction;
import org.omslab.common.model.simulator.VenueInstruction.FaultEnum;
import org.omslab.simulator.config.SimulatorProperties;
import org.omslab.simulator.engine.RecordingSink.Sent;
import org.omslab.simulator.marketdata.ReferencePrices;
import org.omslab.simulator.metrics.SimulatorMetrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0202: what goes wrong with the venue's answer when an instruction names a fault. AAPL is at 170.00; an order fills in three. */
class ExchangeEngineFaultTest {

    private final RecordingSink sink = new RecordingSink();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final SimulatorProperties properties = TestProperties.aapl170(3, Duration.ZERO, 100_000);
    private final ExchangeEngine engine = new ExchangeEngine(
            new OrderEvaluator(properties, ReferencePrices.fixed(properties.referencePrices())),
            properties,
            sink,
            new SimulatorMetrics(meterRegistry));
    private final OrderMessage order = named(market("O1", Side.BUY, "300"));

    @AfterEach
    void tearDown() {
        engine.shutdown();
    }

    // AC-1
    @Test
    void repeatsEachAnswerWithTheSameIds() {
        receive(fault(FaultEnum.REPEAT_ANSWERS), order);

        assertEquals(List.of("ACCEPT", "ACCEPT", "FILL", "FILL", "FILL", "FILL", "FILL", "FILL"), sink.types());
        for (int i = 0; i < sink.sent().size(); i += 2) {
            assertEquals(sink.sent().get(i), sink.sent().get(i + 1));
        }
        assertEquals(3, sent("FILL").stream().map(Sent::execId).distinct().count());
    }

    @Test
    void repeatsAReject() {
        receive(fault(FaultEnum.REPEAT_ANSWERS).rejectReason("no capacity"), order);

        assertEquals(List.of("REJECT", "REJECT"), sink.types());
    }

    @Test
    void repeatsTheCancelOfTheRestButNotTheAnswerToARequest() {
        receive(fault(FaultEnum.REPEAT_ANSWERS).fillQty(new BigDecimal("100")).cancelRest(true), order, update(order, State.LIVE, CancelState.PCXL));

        assertEquals(List.of("ACCEPT", "ACCEPT", "FILL", "FILL", "CANCEL", "CANCEL", "CANCEL_REJECT"), sink.types());
    }

    // AC-2
    @Test
    void losesTheFill() {
        receive(fault(FaultEnum.LOSE_FILL), order, update(order, State.LIVE, CancelState.PCXL));

        assertEquals(List.of("ACCEPT", "CANCEL_REJECT"), sink.types());
        assertEquals("Too late to cancel", sent("CANCEL_REJECT").getFirst().text());
        assertEquals(0, meterRegistry.counter("simulator.executions").count(), "only what was sent is counted");
    }

    @Test
    void afterALostPartFillTheRestIsOpen() {
        receive(fault(FaultEnum.LOSE_FILL).fillQty(new BigDecimal("100")), order, update(order, State.LIVE, CancelState.PCXL));

        assertEquals(List.of("ACCEPT", "CANCEL"), sink.types());
    }

    // AC-2
    @Test
    void losesTheAccept() {
        receive(fault(FaultEnum.LOSE_ACCEPT).fillQty(BigDecimal.ZERO), order);
        assertEquals(List.of(), sink.types());

        receive(update(order, State.LIVE, CancelState.PCXL));
        assertEquals(List.of("CANCEL"), sink.types(), "the venue has the order");
    }

    // AC-3
    @Test
    void sendsTheFillBeforeTheAccept() {
        receive(fault(FaultEnum.FILL_BEFORE_ACCEPT), order);

        assertEquals(List.of("FILL", "ACCEPT"), sink.types());
        assertQty("300", sent("FILL").getFirst().lastQty());
    }

    // AC-4
    @Test
    void reportsMoreThanTheOrder() {
        receive(fault(FaultEnum.OVERFILL), order);

        assertEquals(List.of("ACCEPT", "FILL"), sink.types());
        assertQty("600", sent("FILL").getFirst().lastQty());
    }

    // AC-5
    @Test
    void bustsItsFill() {
        receive(fault(FaultEnum.BUST_FILL), order, update(order, State.LIVE, CancelState.PCXL));

        assertEquals(List.of("ACCEPT", "FILL", "BUST", "CANCEL_REJECT"), sink.types());
        Sent fill = sent("FILL").getFirst();
        assertQty("300", fill.lastQty());
        assertEquals(fill.execId(), sent("BUST").getFirst().execId());
        assertEquals("BUST-" + fill.execId(), sent("BUST").getFirst().commandId());
    }

    // AC-5
    @Test
    void correctsItsFill() {
        receive(fault(FaultEnum.CORRECT_FILL).correctedQty(new BigDecimal("200")), order);

        assertEquals(List.of("ACCEPT", "FILL", "CORRECT"), sink.types());
        Sent fill = sent("FILL").getFirst();
        Sent correction = sent("CORRECT").getFirst();
        assertQty("300", fill.lastQty());
        assertQty("200", correction.lastQty());
        assertEquals(fill.lastPx(), correction.lastPx());
        assertEquals(fill.execId(), correction.text());
        assertNotEquals(fill.execId(), correction.execId());
        assertEquals("CORRECT-" + correction.execId(), correction.commandId());
    }

    @ParameterizedTest
    @EnumSource(value = FaultEnum.class, names = {"REPEAT_ANSWERS", "LOSE_ACCEPT"}, mode = EnumSource.Mode.EXCLUDE)
    void anOrderThatCannotTradeIsAnsweredNormally(FaultEnum fault) {
        receive(fault(fault), named(limit("O1", Side.BUY, "300", "165.00")));

        assertEquals(List.of("ACCEPT"), sink.types());
    }

    @Test
    void countsTheFaultAndLeavesOtherOrdersAlone() {
        receive(fault(FaultEnum.LOSE_ACCEPT), order, market("O2", Side.BUY, "300"));

        assertEquals(1, meterRegistry.counter("simulator.faults", "fault", "LOSE_ACCEPT").count());
        assertEquals(List.of("ACCEPT", "FILL", "FILL", "FILL"), sink.sent().stream().filter(s -> s.orderId().equals("O2")).map(Sent::type).toList());
    }

    // ----------------------------------------------------------------------------------------

    private static VenueInstruction fault(FaultEnum fault) {
        return new VenueInstruction("S1", "C1").fault(fault);
    }

    private static OrderMessage named(OrderMessage order) {
        order.setSessionId("S1");
        order.setClOrdId("C1");
        return order;
    }

    private void receive(VenueInstruction instruction, OrderMessage... messages) {
        engine.instruct(instruction);
        receive(messages);
    }

    private void receive(OrderMessage... messages) {
        for (OrderMessage message : messages) {
            engine.onOrderMessage(message);
        }
        engine.flush();
    }

    private List<Sent> sent(String type) {
        return sink.sent().stream().filter(s -> s.type().equals(type)).toList();
    }

    private static void assertQty(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> expected + " vs " + actual);
    }
}
