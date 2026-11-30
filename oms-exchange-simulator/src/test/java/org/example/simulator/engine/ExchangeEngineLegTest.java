package org.example.simulator.engine;

import static org.example.simulator.engine.TestOrders.market;
import static org.example.simulator.engine.TestOrders.update;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;

import org.example.common.model.msg.CancelState;
import org.example.common.model.msg.OrderMessage;
import org.example.common.model.msg.Side;
import org.example.common.model.msg.State;
import org.example.simulator.config.SimulatorProperties;
import org.example.simulator.marketdata.ReferencePrices;
import org.example.simulator.metrics.SimulatorMetrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * SPEC-0022 AC-1 and AC-12: the venue works market orders (leg MKT) only. A client order stays in the
 * OMS, so its messages reach the simulator but get no acknowledgement, fill or cancel reject; nor does
 * a message from a producer that sets no leg.
 */
class ExchangeEngineLegTest {

    private final RecordingSink sink = new RecordingSink();
    private ExchangeEngine engine;

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.shutdown();
        }
    }

    @Test
    void ignoresClientAndLeglessOrders() {
        engine = engine();
        OrderMessage client = market("C1", Side.BUY, "100");
        client.setLeg("CLI");
        client.setState(State.LIVE);
        OrderMessage clientInUnack = market("C2", Side.BUY, "100");
        clientInUnack.setLeg("CLI");
        OrderMessage legless = market("L1", Side.BUY, "100");
        legless.setLeg(null);

        engine.onOrderMessage(client);
        engine.onOrderMessage(clientInUnack);
        engine.onOrderMessage(legless);
        // A cancel request on a client order is not the venue's either: no "unknown order" reject.
        engine.onOrderMessage(update(clientInUnack, State.LIVE, CancelState.PCXL));
        engine.flush();

        assertEquals(List.of(), sink.types());
    }

    @Test
    void worksMarketOrdersAsBefore() {
        engine = engine();
        OrderMessage placed = market("M1", Side.BUY, "100");
        placed.setLeg("MKT");
        placed.setParentOrderId("C1");
        placed.setRootOrderId("C1");

        engine.onOrderMessage(placed);
        engine.flush();

        assertEquals(List.of("ACCEPT", "FILL"), sink.types());
    }

    private ExchangeEngine engine() {
        SimulatorProperties properties = TestProperties.aapl170(1, Duration.ZERO, 100_000);
        return new ExchangeEngine(
                new OrderEvaluator(properties, ReferencePrices.fixed(properties.referencePrices())),
                properties, sink, new SimulatorMetrics(new SimpleMeterRegistry()));
    }
}
