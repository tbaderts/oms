package org.omslab.core.service.tree;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import org.omslab.common.model.CancelState;
import org.omslab.common.model.NoticeSeverity;
import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.state.CancelStateMachineConfig;
import org.omslab.common.state.CancelStateMachineConfig.Node;
import org.omslab.common.state.OrderStateMachines;
import org.omslab.common.state.StateMachine;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.Cause;
import org.omslab.core.service.OrderEventAppender;
import org.omslab.core.service.notice.OrderNotices;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Resolves a client order's pending cancel or replace once none of its market orders still owes the
 * venue's answer (SPEC-0023). Asked in the transaction of each answer that ripples up, under the tree's
 * root lock, so the market orders it reads cannot change meanwhile and exactly one answer resolves:
 *
 * <ul>
 *   <li><b>cancel (PCXL)</b>: no market order open and the client LIVE → CXL with nothing open (its fills
 *       stay); a market order still open (its cancel was refused), or the client no longer LIVE →
 *       cancelState REJ;
 *   <li><b>replace (PMOD)</b>: a market order still working refused since the client asked → the client keeps its price,
 *       cancelState REJ; otherwise its pending price becomes its price.
 * </ul>
 *
 * The resolution is the client's second event for the command, recorded without its id
 * ({@link OrderEventAppender#appendFollowUpEvent}).
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class PendingRequestResolver {

    private static final StateMachine<Node> CANCEL_STATES = CancelStateMachineConfig.create();

    private final OrderRepository orders;
    private final OrderEventRepository events;
    private final OrderEventAppender appender;
    private final OrderStateMachines stateMachines;

    /** The client order as resolved, or empty when nothing is pending or a market order still owes an answer. */
    public Optional<Order> resolve(Order client, Command command, Cause cause) {
        CancelState pending = client.getCancelState();
        if (pending != CancelState.PCXL && pending != CancelState.PMOD) {
            return Optional.empty();
        }
        if (orders.existsPendingChild(client.getOrderId(), pending)) {
            return Optional.empty();
        }

        Instant now = Instant.now();
        Order.OrderBuilder<?, ?> resolved = client.toBuilder().transactTime(now);
        Event event;
        if (pending == CancelState.PCXL) {
            boolean cancellable = client.getState() == State.LIVE
                    && !orders.existsOpenChild(client.getOrderId())
                    && stateMachines.forOrder(client).isValidTransition(State.LIVE, State.CXL);
            if (cancellable) {
                resolved.state(State.CXL).cancelState(CancelState.CXL).leavesQty(BigDecimal.ZERO).rejectReason(null);
                event = Event.CXL;
            } else {
                String reason = client.getState() == State.LIVE
                        ? "Market orders still open: a cancel was refused or a bust reopened one"
                        : "Nothing left to cancel";
                resolved.cancelState(CancelState.REJ).rejectReason(reason).notices(OrderNotices.append(
                        client.getNotices(), OrderNotices.CANCEL_REJECT, NoticeSeverity.WARNING, reason, now));
                event = Event.CXL_REJ;
            }
        } else {
            long requestVersion = events.findTopByOrderIdAndEventOrderByVersionDesc(client.getOrderId(), Event.REPLACE_REQUEST)
                    .map(OrderEvent::getVersion)
                    .orElse(0L);
            // Only a market order still working that refused decides (D12): one filled in full has answered.
            if (orders.existsOpenChildRefusedReplaceSince(client.getOrderId(), requestVersion)) {
                String reason = "A market order refused the replace";
                resolved.pendingOrderQty(null).pendingPrice(null).cancelState(CancelState.REJ)
                        .rejectReason(reason).notices(OrderNotices.append(
                                client.getNotices(), OrderNotices.REPLACE_REJECT, NoticeSeverity.WARNING, reason, now));
                event = Event.REPLACE_REJ;
            } else {
                if (client.getPendingPrice() != null) {
                    resolved.price(client.getPendingPrice());
                }
                resolved.pendingOrderQty(null).pendingPrice(null).cancelState(null);
                event = Event.REPLACE;
            }
        }

        Order outcome = resolved.build();
        if (!CANCEL_STATES.isValidTransition(Node.of(pending), Node.of(outcome.getCancelState()))) {
            throw new IllegalStateException("cancel state " + pending + " -> " + outcome.getCancelState()
                    + " is not allowed for client order " + client.getOrderId());
        }
        Order saved = orders.saveAndFlush(outcome);
        AppendedEvent appended = appender.appendFollowUpEvent(saved, event, command, cause);
        log.debug("Resolved the pending {} of client order {} as {} v{}, on {} v{}",
                pending, client.getOrderId(), event, appended.orderVersion(), cause.orderId(), cause.orderVersion());
        return Optional.of(saved);
    }
}
