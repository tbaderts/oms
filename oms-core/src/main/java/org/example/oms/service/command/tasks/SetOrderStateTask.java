package org.example.oms.service.command.tasks;

import java.math.BigDecimal;
import java.time.Instant;

import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.common.state.OrderStateMachines;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.sla.OrderSlaRecorder;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Task that sets the initial order state and timestamps for a new order. Uses the state machine
 * to validate the transition from NEW to UNACK.
 *
 * <p>This task:
 * <ul>
 *   <li>Sets order state to UNACK (pending acknowledgment)</li>
 *   <li>Sets transactTime to current timestamp</li>
 *   <li>Sets sendingTime if not already set</li>
 *   <li>Stamps the SLA checkpoints for ingress, acknowledgement and release</li>
 *   <li>Validates state transition using StateMachine</li>
 * </ul>
 *
 * <p>The SLA stamping happens here, before {@code PersistOrderTask}, so the checkpoints reach the
 * database in the same write as the state they describe. The timers are recorded later: time to ack
 * once this transaction commits, processing time when the relay publishes the creation (SPEC-0139).
 * Validation has already passed by this point
 * — {@code ValidateOrderTask} runs earlier in the pipeline — which is what makes this the moment the
 * OMS has genuinely assumed responsibility for the order.
 *
 * @see <a href="file:///oms-knowledge-base/domain/concepts/order-lifecycle.md">Order Lifecycle - Initial State Transition</a>
 * @see <a href="file:///oms-knowledge-base/capabilities/order-sla-monitoring.md">Order SLA Monitoring</a>
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class SetOrderStateTask implements Task<OrderTaskContext> {

    private final OrderSlaRecorder slaRecorder;
    private final OrderStateMachines stateMachines;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Order order = context.getOrder();

        State currentState = order.getState() != null ? order.getState() : State.NEW;

        // Every order has a leg and a root (SPEC-0022): without a leg it is a market order sent to the
        // venue, as every order was before; without a root it is its own. Set here, not where the id
        // is assigned, because that step is skipped for an order that comes with its id (a replay).
        order = order.toBuilder()
                .leg(order.getLeg() != null ? order.getLeg() : org.example.common.model.Leg.MKT)
                .rootOrderId(order.getRootOrderId() != null ? order.getRootOrderId() : order.getOrderId())
                .build();

        // A client order (leg CLI) is LIVE once the OMS accepts it: it is never sent anywhere, its
        // market orders are. A market order is sent to the venue: UNACK (SPEC-0022).
        boolean client = order.getLeg() == org.example.common.model.Leg.CLI;
        State target = client ? State.LIVE : State.UNACK;

        if (!stateMachines.forOrder(order).isValidTransition(currentState, target)) {
            context.markValidationFailed(
                    String.format("Invalid state transition from %s to %s", currentState, target));
            return TaskResult.failed(getName(),
                    String.format("Invalid state transition from %s to %s", currentState, target));
        }

        Instant now = Instant.now();

        // A new order has executed nothing and has everything open (order-lifecycle.md §8.1).
        // Fills derive leavesQty from these, and the cancel request checks leavesQty > 0.
        BigDecimal cumQty = order.getCumQty() != null ? order.getCumQty() : BigDecimal.ZERO;
        BigDecimal leavesQty =
                order.getOrderQty() != null ? order.getOrderQty().subtract(cumQty) : null;

        Order.OrderBuilder<?, ?> builder =
                order.toBuilder()
                        .state(target)
                        .cumQty(cumQty)
                        .leavesQty(leavesQty)
                        .transactTime(now);
        if (client) {
            // Nothing placed in the market yet (SPEC-0022).
            builder.placeQty(BigDecimal.ZERO);
        }

        if (order.getSendingTime() == null) {
            builder.sendingTime(now);
        }

        Order updatedOrder = builder.build();

        // Ingress first: the timers recorded after commit and at publication measure from it, and
        // record nothing if it is missing (SPEC-0139).
        updatedOrder = slaRecorder.stampReceived(updatedOrder, context.getReceivedTime());
        updatedOrder = slaRecorder.stampAcknowledged(updatedOrder);
        if (!client) {
            // Released downstream: a market order only (the stamp's own contract).
            updatedOrder = slaRecorder.stampReleased(updatedOrder);
        }

        context.setOrder(updatedOrder);
        context.setTargetState(target);

        log.debug("Set order state to {} for order: {} at {}", target, order.getClOrdId(), now);

        return TaskResult.success(getName(), "Order state set to " + target);
    }
}
