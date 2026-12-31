package org.omslab.core.service.tree;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.function.Predicate;

import org.omslab.common.model.CancelState;
import org.omslab.common.model.Leg;
import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.orchestration.ConditionalTask;
import org.omslab.common.orchestration.TaskExecutionException;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.common.state.OrderStateMachines;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.Cause;
import org.omslab.core.service.OrderEventAppender;
import org.omslab.core.service.command.LoadedOrders;
import org.omslab.core.service.execution.Notional;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Carries a market order's change to its client order, in the market order's transaction (SPEC-0022):
 * a fill adds to the client's executed quantity and average price, a venue reject, cancel or expiry
 * returns the open quantity to the client's unplaced quantity ({@link ParentEffects}). The client's
 * change is saved and recorded as its own event, which names the market order's event.
 *
 * <p>It runs last in the lifecycle, fill and execution lifecycle pipelines, after the market order's event is
 * recorded, so the cause's version is known. The tree's root is already locked ({@link TreeLock}); at
 * depth two it is the client order. A fill moves a LIVE client to FILLED when nothing is left open; a bust
 * or correction (SPEC-0030) moves it between LIVE and FILLED both ways. A client order that is finished
 * (cancelled, expired, closed) keeps its state: its quantities still change and the event records it.
 *
 * <p>The client update is its own task so that manual allocation can replace it later.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class RippleToParentTask implements ConditionalTask<OrderTaskContext> {

    private static final java.util.Set<Event> EXECUTION_LIFECYCLE = java.util.EnumSet.of(Event.EXEC_BUST, Event.EXEC_WHACK, Event.EXEC_CORRECT);

    private final OrderRepository orders;
    private final OrderEventAppender appender;
    private final OrderStateMachines stateMachines;
    private final PendingRequestResolver resolver;

    @Override
    public Predicate<OrderTaskContext> getPrecondition() {
        return context -> context.getOrder() != null
                && context.getOrder().getLeg() == Leg.MKT
                && context.getOrder().getParentOrderId() != null
                && context.get(TreeLock.ROOT).isPresent();
    }

    @Override
    public String getSkipReason(OrderTaskContext context) {
        return "not a market order placed from a client order";
    }

    @Override
    public TaskResult execute(OrderTaskContext context) throws TaskExecutionException {
        Order child = context.getOrder();
        Order before = context.<Order>get(TreeLock.ORIGINAL).orElse(child);
        // A bust, whack or correction names its own event; it also carries an execution, for the OrderExecution.
        Event childEvent = EXECUTION_LIFECYCLE.contains(context.getEvent())
                ? context.getEvent()
                : context.getExecution() != null
                        ? (child.getState() == State.FILLED ? Event.FILL : Event.PARTIAL_FILL)
                        : context.getEvent();
        BigDecimal lastQty = context.getExecution() != null ? context.getExecution().getLastQty() : null;
        BigDecimal lastPx = context.getExecution() != null ? context.getExecution().getLastPx() : null;

        ParentEffects.ParentEffect effect = childEvent == null
                ? null
                : ParentEffects.of(childEvent, before, child, lastQty, lastPx).orElse(null);
        if (effect == null) {
            return resolveWithoutEffect(child, childEvent, context);
        }

        Order parent = parentOf(child, context);
        if (parent == null || parent.getLeg() != Leg.CLI) {
            return TaskResult.success(getName(), "the parent is not a client order");
        }

        BigDecimal placeQty = orZero(parent.getPlaceQty()).add(effect.placeQtyDelta());
        if (placeQty.signum() < 0) {
            throw new TaskExecutionException(getName(), "placeQty of client order " + parent.getOrderId()
                    + " would fall below zero (" + placeQty + ") after " + childEvent + " of " + child.getOrderId());
        }
        BigDecimal cumQty = orZero(parent.getCumQty()).add(effect.cumQtyDelta());
        BigDecimal notional = parent.getNotional().add(effect.notionalDelta());
        if (notional.signum() < 0) {
            throw new TaskExecutionException(getName(), "The notional of client order " + parent.getOrderId()
                    + " would fall below zero (" + notional + ") after " + childEvent + " of " + child.getOrderId());
        }
        BigDecimal open = parent.getOrderQty().subtract(cumQty);
        // A finished client order (cancelled, expired, closed) keeps nothing open, as the lifecycle left
        // it: end of day expires it before its market orders, whose expiry must not reopen it (design D13).
        boolean finished = parent.getState() == State.CXL || parent.getState() == State.EXP
                || parent.getState() == State.CLOSED || parent.getState() == State.REJ;
        BigDecimal leavesQty = finished ? BigDecimal.ZERO : open;

        Order.OrderBuilder<?, ?> updated = parent.toBuilder()
                .placeQty(placeQty)
                .cumQty(cumQty)
                .notional(notional)
                .leavesQty(leavesQty)
                .transactTime(Instant.now());
        Event parentEvent = effect.parentEvent();
        if (effect.kind() == ParentEffects.Kind.FILL) {
            updated.avgPx(Notional.avgPx(notional, cumQty));
            parentEvent = ParentEffects.fillEvent(open);
            if (leavesQty.signum() == 0
                    && parent.getState() == State.LIVE
                    && stateMachines.forOrder(parent).isValidTransition(State.LIVE, State.FILLED)) {
                updated.state(State.FILLED);
            }
        } else if (effect.kind() == ParentEffects.Kind.EXECUTION) {
            updated.avgPx(Notional.avgPx(notional, cumQty)); // null when everything was busted (SPEC-0030)
            if (leavesQty.signum() == 0 && parent.getState() == State.LIVE
                    && stateMachines.forOrder(parent).isValidTransition(State.LIVE, State.FILLED)) {
                updated.state(State.FILLED);
            } else if (leavesQty.signum() > 0 && parent.getState() == State.FILLED
                    && stateMachines.forOrder(parent).isValidTransition(State.FILLED, State.LIVE)) {
                updated.state(State.LIVE);
            }
        }

        Order saved = orders.saveAndFlush(updated.build());
        AppendedEvent childAppended = context.<AppendedEvent>get(AppendedEvent.KEY).orElseThrow(() -> new TaskExecutionException(
                getName(), "the market order's event is not in the context"));
        Cause cause = new Cause(child.getOrderId(), childAppended.orderVersion());
        AppendedEvent appended = appender.appendOrderEvent(saved, parentEvent, context.getCommand(), cause);
        context.put(TreeLock.ROOT, saved);

        // The answer that leaves no market order pending resolves the client's cancel or replace
        // (SPEC-0023): a fill that finishes a market order counts as its answer.
        resolver.resolve(saved, context.getCommand(), cause).ifPresent(resolved -> context.put(TreeLock.ROOT, resolved));

        log.debug("Rippled {} of market order {} v{} to client order {} as {} v{}: placeQty {}, cumQty {}, state {}",
                childEvent, child.getOrderId(), childAppended.orderVersion(), parent.getOrderId(), parentEvent,
                appended.orderVersion(),
                placeQty, cumQty, saved.getState());
        return TaskResult.success(getName(), parentEvent + " recorded on client order " + parent.getOrderId());
    }

    /**
     * A market order event that moves nothing on its client order may still leave none of the client's
     * market orders pending, an administrative CLOSE for one (SPEC-0023 D11): the client's pending cancel
     * or replace then resolves on it, caused by that event.
     */
    private TaskResult resolveWithoutEffect(Order child, Event childEvent, OrderTaskContext context)
            throws TaskExecutionException {
        Order parent = parentOf(child, context);
        boolean pending = parent != null && parent.getLeg() == Leg.CLI
                && (parent.getCancelState() == CancelState.PCXL || parent.getCancelState() == CancelState.PMOD);
        if (!pending) {
            return TaskResult.success(getName(), childEvent + " does not change the client order");
        }
        AppendedEvent childAppended = context.<AppendedEvent>get(AppendedEvent.KEY).orElseThrow(() -> new TaskExecutionException(
                getName(), "the market order's event is not in the context"));
        return resolver.resolve(parent, context.getCommand(), new Cause(child.getOrderId(), childAppended.orderVersion()))
                .map(resolved -> {
                    context.put(TreeLock.ROOT, resolved);
                    return TaskResult.success(getName(), childEvent + " of " + child.getOrderId()
                            + " resolved the pending request of client order " + parent.getOrderId());
                })
                .orElseGet(() -> TaskResult.success(getName(), childEvent + " does not change the client order"));
    }

    /** The parent: the locked root at depth two, else loaded under the root's lock. */
    private Order parentOf(Order child, OrderTaskContext context) {
        Order root = context.<Order>get(TreeLock.ROOT).orElse(null);
        if (root != null && root.getOrderId().equals(child.getParentOrderId())) {
            return root;
        }
        return orders.findLockedByOrderId(child.getParentOrderId())
                .map(parent -> {
                    LoadedOrders.remember(parent);
                    return parent;
                })
                .orElse(null);
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}
