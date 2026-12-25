package org.example.oms.service.tree;

import java.math.BigDecimal;
import java.util.Optional;

import org.example.common.model.Order;
import org.example.oms.model.Event;
import org.example.oms.service.execution.Notional;

/**
 * What a market order's change does to its client order (SPEC-0022), following the quantity
 * calculation paper (domain/concepts/order-quantity-calculations.md §4 and §7):
 *
 * <ul>
 *   <li>a fill, partial or full, adds its lastQty to the client's cumQty (straight-through allocation);
 *   <li>a venue reject, a cancel or an expiry returns the market order's open quantity (its leavesQty
 *       before the change) to the client's unplaced quantity: placeQty falls by it. For a market
 *       order rejected unfilled that is its orderQty;
 *   <li>a venue refusal of a cancel or replace is recorded on the client (CHILD_CXL_REJ,
 *       CHILD_REPLACE_REJ); a replace moves placeQty by the market order's orderQty change
 *       (CHILD_REPLACE) (SPEC-0023);
 *   <li>a bust, whack or correction of one of its executions: executed quantity, average price and
 *       the state both ways, and placed quantity when the market order is finished and does not reopen
 *       it (CHILD_EXEC_BUST, CHILD_EXEC_CORRECT) (SPEC-0030);
 *   <li>anything else (acknowledgement, cancel or replace request, close) leaves the client alone.
 * </ul>
 *
 * Placement itself is recorded by the placement pipeline, not here.
 */
public final class ParentEffects {

    private ParentEffects() {}

    /**
     * Whether the effect adds executed quantity (a fill), returns placed quantity, or recomputes the
     * client from a market order's execution taken off or corrected (SPEC-0030).
     */
    public enum Kind { FILL, RETURN, EXECUTION }

    /**
     * One effect on the client order.
     *
     * @param parentEvent the client's event; for a fill, decided by {@link #fillEvent} once the
     *     client's open quantity is known
     * @param notionalDelta what the client's running notional changes by (SPEC-0143)
     */
    public record ParentEffect(
            Kind kind, Event parentEvent, BigDecimal placeQtyDelta, BigDecimal cumQtyDelta, BigDecimal notionalDelta) {}

    /**
     * The effect of the market order's {@code childEvent} on its client order.
     *
     * @param childBefore the market order before the change
     * @param lastQty the fill's quantity, for a fill
     * @param lastPx the fill's price, for a fill
     */
    public static Optional<ParentEffect> of(
            Event childEvent, Order childBefore, Order childAfter, BigDecimal lastQty, BigDecimal lastPx) {
        return switch (childEvent) {
            case PARTIAL_FILL, FILL -> Optional.of(
                    new ParentEffect(Kind.FILL, Event.PARTIAL_FILL, BigDecimal.ZERO, lastQty, Notional.of(lastQty, lastPx)));
            case REJ -> returned(Event.CHILD_REJ, childBefore);
            case CXL -> returned(Event.CHILD_CXL, childBefore);
            case EXP -> returned(Event.CHILD_EXP, childBefore);
            // SPEC-0023: the venue's answers to a cancel or replace request.
            case CXL_REJ -> recorded(Event.CHILD_CXL_REJ);
            case REPLACE_REJ -> recorded(Event.CHILD_REPLACE_REJ);
            case REPLACE -> Optional.of(new ParentEffect(Kind.RETURN, Event.CHILD_REPLACE,
                    childAfter.getOrderQty().subtract(childBefore.getOrderQty()), BigDecimal.ZERO, BigDecimal.ZERO));
            // SPEC-0030: a bust, whack or correction moves the executed quantity; the placed quantity moves only
            // when the market order does not reopen it (its footprint is filled plus open quantity).
            case EXEC_BUST, EXEC_WHACK -> execution(Event.CHILD_EXEC_BUST, childBefore, childAfter);
            case EXEC_CORRECT -> execution(Event.CHILD_EXEC_CORRECT, childBefore, childAfter);
            default -> Optional.empty();
        };
    }

    private static Optional<ParentEffect> execution(Event parentEvent, Order before, Order after) {
        BigDecimal cumQtyDelta = orZero(after.getCumQty()).subtract(orZero(before.getCumQty()));
        BigDecimal placeQtyDelta = footprint(after).subtract(footprint(before));
        return Optional.of(new ParentEffect(Kind.EXECUTION, parentEvent, placeQtyDelta, cumQtyDelta,
                after.getNotional().subtract(before.getNotional())));
    }

    /** What a market order takes of its client's placed quantity: its filled plus its open quantity. */
    public static BigDecimal footprint(Order child) {
        return orZero(child.getCumQty()).add(orZero(child.getLeavesQty()));
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    /** An answer the client order records, with nothing to add or return. */
    private static Optional<ParentEffect> recorded(Event parentEvent) {
        return Optional.of(new ParentEffect(Kind.RETURN, parentEvent, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));
    }

    /** The client's event for a fill: FILL when nothing is left open, else PARTIAL_FILL. */
    public static Event fillEvent(BigDecimal clientLeavesQty) {
        return clientLeavesQty.signum() == 0 ? Event.FILL : Event.PARTIAL_FILL;
    }

    private static Optional<ParentEffect> returned(Event parentEvent, Order childBefore) {
        BigDecimal open = childBefore.getLeavesQty() != null
                ? childBefore.getLeavesQty()
                : childBefore.getOrderQty().subtract(childBefore.getCumQty() != null ? childBefore.getCumQty() : BigDecimal.ZERO);
        return Optional.of(new ParentEffect(Kind.RETURN, parentEvent, open.negate(), BigDecimal.ZERO, BigDecimal.ZERO));
    }
}
