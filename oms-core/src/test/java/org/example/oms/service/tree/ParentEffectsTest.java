package org.example.oms.service.tree;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;

import org.example.common.model.Order;
import org.example.oms.model.Event;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** SPEC-0022 AC-6 to AC-8: what a market order's change does to its client order. */
class ParentEffectsTest {

    /** A market order of 400 with 100 filled: 300 open before the change. */
    private final Order before = Order.builder().orderId("M").orderQty(new BigDecimal("400"))
            .cumQty(new BigDecimal("100")).leavesQty(new BigDecimal("300")).build();

    @Test
    void fillsAddToTheClientsExecutedQuantity() {
        for (Event fill : new Event[] {Event.PARTIAL_FILL, Event.FILL}) {
            ParentEffects.ParentEffect effect = ParentEffects.of(fill, before, before, new BigDecimal("50"), new BigDecimal("170")).orElseThrow();
            assertEquals(ParentEffects.Kind.FILL, effect.kind(), fill.name());
            assertEquals(0, new BigDecimal("50").compareTo(effect.cumQtyDelta()));
            assertEquals(0, BigDecimal.ZERO.compareTo(effect.placeQtyDelta()));
        }
    }

    @Test
    void theClientsFillEventFollowsItsOpenQuantity() {
        assertEquals(Event.PARTIAL_FILL, ParentEffects.fillEvent(new BigDecimal("900")));
        assertEquals(Event.FILL, ParentEffects.fillEvent(BigDecimal.ZERO));
    }

    @Test
    void rejectCancelAndExpiryReturnTheOpenQuantity() {
        assertReturnsOpen(Event.REJ, Event.CHILD_REJ);
        assertReturnsOpen(Event.CXL, Event.CHILD_CXL);
        assertReturnsOpen(Event.EXP, Event.CHILD_EXP);
    }

    /** An unfilled market order rejected from UNACK returns its whole orderQty, as the paper says. */
    @Test
    void anUnfilledRejectReturnsItsOrderQuantity() {
        Order unfilled = Order.builder().orderId("M").orderQty(new BigDecimal("400"))
                .cumQty(BigDecimal.ZERO).leavesQty(new BigDecimal("400")).build();

        ParentEffects.ParentEffect effect = ParentEffects.of(Event.REJ, unfilled, unfilled, null, null).orElseThrow();

        assertEquals(0, new BigDecimal("-400").compareTo(effect.placeQtyDelta()));
    }

    /** SPEC-0023: a market order's refused cancel or replace is recorded on the client, no quantity moves. */
    @Test
    void refusalsAreRecordedWithoutQuantities() {
        for (Event[] pair : new Event[][] {{Event.CXL_REJ, Event.CHILD_CXL_REJ}, {Event.REPLACE_REJ, Event.CHILD_REPLACE_REJ}}) {
            ParentEffects.ParentEffect effect = ParentEffects.of(pair[0], before, before, null, null).orElseThrow();
            assertEquals(pair[1], effect.parentEvent());
            assertEquals(0, BigDecimal.ZERO.compareTo(effect.placeQtyDelta()));
            assertEquals(0, BigDecimal.ZERO.compareTo(effect.cumQtyDelta()));
        }
    }

    /** SPEC-0023: a replaced market order moves the client's placed quantity by its quantity change. */
    @Test
    void replaceMovesPlacedQuantityByTheChange() {
        Order up = before.toBuilder().orderQty(new BigDecimal("500")).build();
        Order down = before.toBuilder().orderQty(new BigDecimal("250")).build();

        assertEquals(0, new BigDecimal("100").compareTo(
                ParentEffects.of(Event.REPLACE, before, up, null, null).orElseThrow().placeQtyDelta()));
        assertEquals(0, new BigDecimal("-150").compareTo(
                ParentEffects.of(Event.REPLACE, before, down, null, null).orElseThrow().placeQtyDelta()));
        ParentEffects.ParentEffect priceOnly = ParentEffects.of(Event.REPLACE, before, before, null, null).orElseThrow();
        assertEquals(Event.CHILD_REPLACE, priceOnly.parentEvent());
        assertEquals(0, BigDecimal.ZERO.compareTo(priceOnly.placeQtyDelta()));
    }

    /** SPEC-0030: a bust of an open market order reopens what it took off: placed quantity unchanged. */
    @Test
    void bustOfAnOpenMarketOrderMovesOnlyExecutedQuantity() {
        Order after = before.toBuilder().cumQty(new BigDecimal("60")).leavesQty(new BigDecimal("340")).build();
        for (Event bust : new Event[] {Event.EXEC_BUST, Event.EXEC_WHACK}) {
            ParentEffects.ParentEffect effect = ParentEffects.of(bust, before, after, null, null).orElseThrow();
            assertEquals(ParentEffects.Kind.EXECUTION, effect.kind());
            assertEquals(Event.CHILD_EXEC_BUST, effect.parentEvent(), bust.name());
            assertEquals(0, new BigDecimal("-40").compareTo(effect.cumQtyDelta()));
            assertEquals(0, BigDecimal.ZERO.compareTo(effect.placeQtyDelta()));
        }
    }

    /** SPEC-0030: a finished market order does not reopen, so the busted quantity is unplaced again. */
    @Test
    void bustOfAFinishedMarketOrderReturnsPlacedQuantity() {
        Order cancelled = before.toBuilder().leavesQty(BigDecimal.ZERO).build();
        Order after = cancelled.toBuilder().cumQty(new BigDecimal("60")).build();

        ParentEffects.ParentEffect effect = ParentEffects.of(Event.EXEC_BUST, cancelled, after, null, null).orElseThrow();

        assertEquals(0, new BigDecimal("-40").compareTo(effect.cumQtyDelta()));
        assertEquals(0, new BigDecimal("-40").compareTo(effect.placeQtyDelta()));
    }

    /** SPEC-0030: a correction moves the client by its change. */
    @Test
    void correctionMovesExecutedQuantityByItsChange() {
        Order after = before.toBuilder().cumQty(new BigDecimal("150")).leavesQty(new BigDecimal("250")).build();

        ParentEffects.ParentEffect effect = ParentEffects.of(Event.EXEC_CORRECT, before, after, null, null).orElseThrow();

        assertEquals(Event.CHILD_EXEC_CORRECT, effect.parentEvent());
        assertEquals(0, new BigDecimal("50").compareTo(effect.cumQtyDelta()));
        assertEquals(0, BigDecimal.ZERO.compareTo(effect.placeQtyDelta()));
    }

    /** SPEC-0143 AC-5. */
    @Test
    void notionalDeltaOfAFillABustAndACorrection() {
        Order filled = before.toBuilder().notional(new BigDecimal("17000")).build();
        Order busted = filled.toBuilder().cumQty(new BigDecimal("60")).notional(new BigDecimal("10200")).build();
        Order corrected = filled.toBuilder().cumQty(new BigDecimal("150")).notional(new BigDecimal("25650")).build();

        assertNotionalDelta("8525", Event.PARTIAL_FILL, filled, filled, "50", "170.5");
        assertNotionalDelta("8525", Event.FILL, filled, filled, "50", "170.5");
        assertNotionalDelta("-6800", Event.EXEC_BUST, filled, busted, null, null);
        assertNotionalDelta("-6800", Event.EXEC_WHACK, filled, busted, null, null);
        assertNotionalDelta("8650", Event.EXEC_CORRECT, filled, corrected, null, null);
        for (Event other : new Event[] {Event.REJ, Event.CXL, Event.EXP, Event.CXL_REJ, Event.REPLACE_REJ, Event.REPLACE}) {
            assertNotionalDelta("0", other, filled, filled, null, null);
        }
    }

    private static void assertNotionalDelta(String expected, Event event, Order before, Order after, String lastQty, String lastPx) {
        BigDecimal delta = ParentEffects.of(event, before, after, lastQty == null ? null : new BigDecimal(lastQty),
                lastPx == null ? null : new BigDecimal(lastPx)).orElseThrow().notionalDelta();
        assertEquals(0, new BigDecimal(expected).compareTo(delta), event + ": " + delta);
    }

    @ParameterizedTest
    @EnumSource(value = Event.class, names = {"NEW_ORDER", "ACK", "CXL_REQUEST", "CLOSE",
            "PLACE", "CHILD_REJ", "CHILD_CXL", "CHILD_EXP",
            "REPLACE_REQUEST", "CHILD_CXL_REJ", "CHILD_REPLACE", "CHILD_REPLACE_REJ", "CHILD_EXEC_BUST", "CHILD_EXEC_CORRECT"})
    void otherEventsLeaveTheClientAlone(Event event) {
        assertTrue(ParentEffects.of(event, before, before, null, null).isEmpty(), event.name());
    }

    private void assertReturnsOpen(Event childEvent, Event parentEvent) {
        ParentEffects.ParentEffect effect = ParentEffects.of(childEvent, before, before, null, null).orElseThrow();
        assertEquals(ParentEffects.Kind.RETURN, effect.kind());
        assertEquals(parentEvent, effect.parentEvent(), childEvent.name());
        assertEquals(0, new BigDecimal("-300").compareTo(effect.placeQtyDelta()), "the 300 still open");
        assertEquals(0, BigDecimal.ZERO.compareTo(effect.cumQtyDelta()));
    }
}
