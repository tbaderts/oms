package org.example.common.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.example.common.model.Leg;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.junit.jupiter.api.Test;

/** One state machine configuration per leg (SPEC-0022, AC-1 and AC-10). */
class OrderStateMachinesTest {

    private final OrderStateMachines machines = new OrderStateMachines();

    @Test
    void marketOrdersAndOrdersWithoutLegRunTheProductMachine() {
        var standalone = machines.forOrder(Order.builder().orderId("ORD-1").leg(Leg.MKT).build());
        var child = machines.forOrder(Order.builder().orderId("ORD-2").leg(Leg.MKT).parentOrderId("C").rootOrderId("C").build());
        var legacy = machines.forOrder(Order.builder().orderId("ORD-3").build());

        assertSame(standalone, child);
        assertSame(standalone, legacy, "an order without a leg is a market order");
        assertEquals(OrderStateMachineConfig.product().getTerminalStates(), standalone.getTerminalStates());
        assertEquals(
                OrderStateMachineConfig.product().getValidTransitions(State.LIVE),
                standalone.getValidTransitions(State.LIVE));
    }

    @Test
    void clientAndMarketConfigurations() {
        var client = machines.forOrder(Order.builder().orderId("C").leg(Leg.CLI).build());
        var market = machines.forOrder(Order.builder().orderId("M").leg(Leg.MKT).build());
        assertNotSame(client, market);

        // A client order is LIVE once the OMS accepts it: it is never sent anywhere.
        assertTrue(client.isValidTransition(State.NEW, State.LIVE));
        assertFalse(client.isValidTransition(State.NEW, State.UNACK));
        assertTrue(client.isValidTransition(State.LIVE, State.FILLED));
        assertTrue(client.isValidTransition(State.LIVE, State.CXL));
        assertTrue(client.isValidTransition(State.LIVE, State.EXP));
        assertTrue(client.isValidTransition(State.LIVE, State.CLOSED));
        assertFalse(client.isValidTransition(State.LIVE, State.REJ), "children's rejects never reject the client order");
        assertTrue(client.isValidTransition(State.FILLED, State.LIVE), "kept for busts (SPEC-0030)");
        for (State finished : new State[] {State.FILLED, State.CXL, State.EXP}) {
            assertTrue(client.isValidTransition(finished, State.CLOSED), finished + " closes");
        }
        assertEquals(java.util.Set.of(State.CLOSED), client.getTerminalStates());

        // A market order is unchanged: sent (UNACK), then acknowledged by the venue.
        assertTrue(market.isValidTransition(State.NEW, State.UNACK));
        assertFalse(market.isValidTransition(State.NEW, State.LIVE));
    }
}
