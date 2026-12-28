package org.example.oms.service.lifecycle.tasks;

import java.math.BigDecimal;
import java.util.Optional;

import org.example.common.model.CancelState;
import org.example.common.model.Leg;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.common.state.CancelStateMachineConfig;
import org.example.common.state.CancelStateMachineConfig.Node;
import org.example.common.state.OrderStateMachines;
import org.example.common.state.StateMachine;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.lifecycle.LifecycleAction;
import org.example.oms.service.lifecycle.ReplaceValues;
import org.example.oms.service.tree.ClientLimit;
import org.example.oms.service.tree.FanOut;
import org.example.oms.service.tree.TreeLock;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Decides whether a lifecycle action may be applied to the order as it stands.
 *
 * <p>State changes are checked against the standard state machine, the same instance every other
 * processor uses. The two cancel-state-only actions are checked against the cancel state machine
 * ({@link CancelStateMachineConfig}, SPEC-0044), plus what they require of the order itself. Each
 * precondition stops holding once its action has been applied, which is what makes the commands
 * idempotent: a redelivered command is refused here and writes nothing.
 *
 * @see <a href="file:///oms-knowledge-base/domain/concepts/order-lifecycle.md">Order Lifecycle</a>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ValidateLifecycleActionTask implements Task<OrderTaskContext> {

    private final OrderStateMachines stateMachines;
    private final org.example.oms.repository.OrderRepository orderRepository;

    private final StateMachine<Node> cancelStates = CancelStateMachineConfig.create();

    @Override
    public TaskResult execute(OrderTaskContext context) {
        LifecycleAction action = context.getLifecycleAction();
        Order order = context.getOrder();
        State state = order.getState() != null ? order.getState() : State.NEW;

        // A cancel reject on an order with a pending replace refuses the replace (FIX CxlRejResponseTo 2,
        // SPEC-0023).
        if (action == LifecycleAction.CANCEL_REJECT && order.getCancelState() == CancelState.PMOD) {
            action = LifecycleAction.REPLACE_REJECT;
            context.setLifecycleAction(action);
        }

        // One request at a time (SPEC-0023): no replace while a cancel or replace is pending, and on a
        // client order no cancel either. A market order may still be cancelled while its replace is
        // pending (PMOD → PCXL), as before.
        boolean pending = order.getCancelState() == CancelState.PCXL || order.getCancelState() == CancelState.PMOD;
        if (pending && (action == LifecycleAction.REPLACE_REQUEST
                || (action == LifecycleAction.CANCEL_REQUEST && order.getLeg() == Leg.CLI))) {
            return refuse(context, "a cancel or replace is already pending on order " + order.getOrderId());
        }

        if (order.getLeg() != Leg.CLI && order.getParentOrderId() != null
                && (action == LifecycleAction.CANCEL_REQUEST || action == LifecycleAction.REPLACE_REQUEST)) {
            // The client's request owns its market orders until it is answered (SPEC-0023 design §6).
            Order client = clientOf(order, context).orElse(null);
            if (client != null
                    && (client.getCancelState() == CancelState.PCXL || client.getCancelState() == CancelState.PMOD)) {
                return refuse(context, "a cancel or replace is pending on client order " + client.getOrderId()
                        + "; market order " + order.getOrderId() + " waits for it");
            }
        }

        if (action == LifecycleAction.REPLACE && order.getPendingOrderQty() != null) {
            // Fills since the request may have overtaken the pending quantity (D14).
            BigDecimal filled = orZero(order.getCumQty());
            int cmp = order.getPendingOrderQty().compareTo(filled);
            if (cmp < 0) {
                return refuse(context, "pending orderQty " + plain(order.getPendingOrderQty())
                        + " is below the executed quantity " + plain(filled));
            }
            if (cmp == 0 && order.getState() == State.LIVE
                    && !stateMachines.forOrder(order).isValidTransition(State.LIVE, State.FILLED)) {
                return refuse(context, "order " + order.getOrderId() + " cannot become FILLED");
            }
        }

        if (action == LifecycleAction.REPLACE_REQUEST) {
            String problem = replaceProblem(order, context);
            if (problem != null) {
                return refuse(context, problem);
            }
        }

        if (order.getLeg() == Leg.CLI) {
            // A client order is never at a venue (SPEC-0022): what a venue reports addresses its market
            // orders. Its requests either complete at once or fan out to its open market orders (SPEC-0023).
            switch (action) {
                case ACCEPT, REJECT, CANCEL, CANCEL_REJECT, REPLACE, REPLACE_REJECT -> {
                    return refuse(context, action + " addresses a market order; " + order.getOrderId() + " is a client order");
                }
                case CANCEL_REQUEST -> {
                    if (orderRepository.existsOpenChild(order.getOrderId())) {
                        String waiting = childAwaitingAnswer(order);
                        if (waiting != null) {
                            return refuse(context, waiting);
                        }
                        context.put(FanOut.KEY, true);
                    } else {
                        action = LifecycleAction.CANCEL_CLIENT;
                        context.setLifecycleAction(action);
                    }
                }
                case REPLACE_REQUEST -> {
                    ReplaceValues values = context.<ReplaceValues>get(ReplaceValues.KEY).orElseThrow();
                    boolean priceChanges = values.price() != null && !sameValue(values.price(), order.getPrice());
                    if (priceChanges && orderRepository.existsOpenChild(order.getOrderId())) {
                        // The price goes to the venue through the market orders; a quantity applies now.
                        String waiting = childAwaitingAnswer(order);
                        if (waiting != null) {
                            return refuse(context, waiting);
                        }
                    }
                    boolean pricedChildOpen = priceChanges && orderRepository.findOpenChildren(order.getOrderId()).stream()
                            .anyMatch(child -> ReplaceValues.isPriced(child.getOrdType()));
                    if (pricedChildOpen) {
                        context.put(FanOut.KEY, true);
                    } else {
                        action = LifecycleAction.REPLACE_CLIENT;
                        context.setLifecycleAction(action);
                    }
                }
                default -> { }
            }
        }

        boolean allowed =
                switch (action) {
                    // Only an acknowledgement of an order awaiting one: FILLED → LIVE is in the machine for
                    // busts only (SPEC-0044), so the source state is named here.
                    case ACCEPT -> state == State.UNACK
                            && stateMachines.forOrder(order).isValidTransition(state, action.getTargetState());
                    case REJECT, CANCEL, EXPIRE, CLOSE, CANCEL_CLIENT ->
                            stateMachines.forOrder(order).isValidTransition(state, action.getTargetState());
                    case CANCEL_REQUEST ->
                            state == State.LIVE
                                    && isPositive(order.getLeavesQty())
                                    && cancelStates.isValidTransition(Node.of(order.getCancelState()), Node.PCXL);
                    // A pending cancel survives expiry and close; a CLOSED order still takes nothing more.
                    case CANCEL_REJECT ->
                            state != State.CLOSED
                                    && cancelStates.isValidTransition(Node.of(order.getCancelState()), Node.REJ);
                    // A working order: LIVE, or a market order the venue has not acknowledged yet.
                    case REPLACE_REQUEST ->
                            (state == State.LIVE || (state == State.UNACK && order.getLeg() != Leg.CLI))
                                    && cancelStates.isValidTransition(Node.of(order.getCancelState()), Node.PMOD);
                    case REPLACE ->
                            (state == State.LIVE || state == State.UNACK)
                                    && order.getCancelState() == CancelState.PMOD
                                    && (order.getPendingOrderQty() != null || order.getPendingPrice() != null);
                    case REPLACE_CLIENT -> state == State.LIVE;
                    case REPLACE_REJECT ->
                            state != State.CLOSED
                                    && cancelStates.isValidTransition(Node.of(order.getCancelState()), Node.REJ);
                };

        if (!allowed) {
            String message =
                    String.format(
                            "%s not allowed for order %s in state %s/%s",
                            action, order.getOrderId(), state, order.getCancelState());
            context.markValidationFailed(message);
            log.debug("Lifecycle action refused: {}", message);
            return TaskResult.failed(getName(), message);
        }

        return TaskResult.success(getName(), action + " allowed for order " + order.getOrderId());
    }

    private TaskResult refuse(OrderTaskContext context, String message) {
        context.markValidationFailed(message);
        log.debug("Lifecycle action refused: {}", message);
        return TaskResult.failed(getName(), message);
    }

    /**
     * What is wrong with a replace request, or null (SPEC-0023): it must ask for a change, never below
     * what is executed, never a client order below its placed quantity, and never a placed market order
     * beyond what its client order has left to place.
     */
    private String replaceProblem(Order order, OrderTaskContext context) {
        ReplaceValues values = context.<ReplaceValues>get(ReplaceValues.KEY).orElse(new ReplaceValues(null, null));
        BigDecimal qty = values.orderQty();
        BigDecimal price = values.price();
        if (qty == null && price == null) {
            return "replace asks for no change (orderQty or price)";
        }
        if (qty != null && qty.signum() <= 0) {
            return "orderQty must be positive";
        }
        if (price != null && price.signum() <= 0) {
            return "price must be positive";
        }
        if (price != null && !ReplaceValues.isPriced(order.getOrdType())) {
            return "a " + order.getOrdType() + " order has no price to replace";
        }
        if ((qty == null || sameValue(qty, order.getOrderQty())) && (price == null || sameValue(price, order.getPrice()))) {
            return "replace changes nothing on order " + order.getOrderId();
        }
        BigDecimal cumQty = order.getCumQty() != null ? order.getCumQty() : BigDecimal.ZERO;
        if (qty != null && qty.compareTo(cumQty) < 0) {
            return "orderQty " + plain(qty) + " is below the executed quantity " + plain(cumQty);
        }
        if (qty != null && qty.compareTo(cumQty) == 0 && order.getState() == State.LIVE
                && !stateMachines.forOrder(order).isValidTransition(State.LIVE, State.FILLED)) {
            return "orderQty " + plain(qty) + " would leave nothing open, and order " + order.getOrderId()
                    + " cannot become FILLED";
        }
        if (qty != null && order.getLeg() == Leg.CLI) {
            BigDecimal placed = order.getPlaceQty() != null ? order.getPlaceQty() : BigDecimal.ZERO;
            BigDecimal pendingIncreases = orZero(orderRepository.sumPendingIncreases(order.getOrderId()));
            if (qty.compareTo(placed.add(pendingIncreases)) < 0) {
                return "orderQty " + plain(qty) + " is below the placed quantity " + plain(placed)
                        + (pendingIncreases.signum() > 0 ? " plus pending increases " + plain(pendingIncreases) : "")
                        + " of client order " + order.getOrderId() + "; reduce or cancel market orders first";
            }
        }
        if (qty != null && order.getLeg() != Leg.CLI && order.getParentOrderId() != null) {
            BigDecimal increase = qty.subtract(order.getOrderQty());
            Order client = context.<Order>get(TreeLock.ROOT).orElse(null);
            if (increase.signum() > 0 && client != null && client.getLeg() == Leg.CLI
                    && client.getOrderId().equals(order.getParentOrderId())) {
                BigDecimal unplaced = client.getOrderQty()
                        .subtract(client.getPlaceQty() != null ? client.getPlaceQty() : BigDecimal.ZERO)
                        .subtract(orderRepository.sumPendingIncreases(client.getOrderId()));
                if (increase.compareTo(unplaced) > 0) {
                    return "orderQty increase " + plain(increase) + " of market order " + order.getOrderId()
                            + " exceeds the unplaced quantity " + plain(unplaced) + " of client order " + client.getOrderId();
                }
            }
        }
        if (price != null && !sameValue(price, order.getPrice()) && order.getLeg() != Leg.CLI) {
            // Only a price that moves (SPEC-0178 D3): an order already beyond the limit can still be made smaller.
            return clientOf(order, context).map(client -> ClientLimit.priceProblem(client, price)).orElse(null);
        }
        return null;
    }

    /**
     * The client order a market order was placed from: the tree's locked root, or the stored one when it was created
     * under another root.
     */
    private Optional<Order> clientOf(Order order, OrderTaskContext context) {
        if (order.getParentOrderId() == null) {
            return Optional.empty();
        }
        return context.<Order>get(TreeLock.ROOT)
                .filter(root -> root.getOrderId().equals(order.getParentOrderId()))
                .or(() -> orderRepository.findByOrderId(order.getParentOrderId()))
                .filter(parent -> parent.getLeg() == Leg.CLI);
    }

    /**
     * Why a client order can't fan out a request now: an open market order still awaits the venue's
     * answer to a request of its own (SPEC-0023 D9). Null when none does.
     */
    private String childAwaitingAnswer(Order client) {
        return orderRepository.findPendingChildIds(client.getOrderId()).stream().findFirst()
                .map(id -> "market order " + id + " of client order " + client.getOrderId()
                        + " is awaiting the venue's answer to a cancel or replace")
                .orElse(null);
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    private static boolean sameValue(BigDecimal a, BigDecimal b) {
        return a != null && b != null && a.compareTo(b) == 0;
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
