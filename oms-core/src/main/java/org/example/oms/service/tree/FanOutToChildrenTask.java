package org.example.oms.service.tree;

import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;

import org.example.common.model.CancelState;
import org.example.common.model.Order;
import org.example.common.orchestration.ConditionalTask;
import org.example.common.orchestration.TaskExecutionException;
import org.example.common.orchestration.TaskResult;
import org.example.common.state.CancelStateMachineConfig;
import org.example.common.state.CancelStateMachineConfig.Node;
import org.example.common.state.StateMachine;
import org.example.oms.model.Event;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.Cause;
import org.example.oms.service.OrderEventAppender;
import org.example.oms.service.command.LoadedOrders;
import org.example.oms.service.lifecycle.LifecycleAction;
import org.example.oms.service.lifecycle.ReplaceValues;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Carries a client order's cancel request, or the price of its replace request, to each of its open
 * market orders (SPEC-0023 §1). It runs after the client's request is recorded, so each market order's
 * request names it as the cause, and in the same transaction under the tree's root lock, so the set of
 * open market orders cannot change meanwhile.
 *
 * <p>Each market order asked goes to PCXL (cancel) or PMOD with the client's new price pending
 * (replace); the venue's answers ripple back up through {@link RippleToParentTask}, and the last one
 * resolves the client ({@link PendingRequestResolver}).
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class FanOutToChildrenTask implements ConditionalTask<OrderTaskContext> {

    private static final StateMachine<Node> CANCEL_STATES = CancelStateMachineConfig.create();

    private final OrderRepository orders;
    private final OrderEventAppender appender;

    @Override
    public Predicate<OrderTaskContext> getPrecondition() {
        return context -> context.getOrder() != null && context.get(FanOut.KEY).isPresent();
    }

    @Override
    public String getSkipReason(OrderTaskContext context) {
        return "nothing to fan out";
    }

    @Override
    public TaskResult execute(OrderTaskContext context) throws TaskExecutionException {
        Order client = context.getOrder();
        boolean replace = context.getLifecycleAction() == LifecycleAction.REPLACE_REQUEST;
        long clientVersion = context.<Long>get("eventVersion").orElseThrow(() -> new TaskExecutionException(
                getName(), "the client order's event version is not in the context"));
        Cause cause = new Cause(client.getOrderId(), clientVersion);
        ReplaceValues values = context.<ReplaceValues>get(ReplaceValues.KEY).orElse(null);
        if (replace && (values == null || values.price() == null)) {
            throw new TaskExecutionException(getName(), "a replace fans out its price, and none was given");
        }

        // A price goes only to market orders whose type carries one (D13).
        List<Order> children = orders.findOpenChildren(client.getOrderId()).stream()
                .filter(child -> !replace || ReplaceValues.isPriced(child.getOrdType()))
                .toList();
        Instant now = Instant.now();
        for (Order child : children) {
            CancelState target = replace ? CancelState.PMOD : CancelState.PCXL;
            if (!CANCEL_STATES.isValidTransition(Node.of(child.getCancelState()), Node.of(target))) {
                throw new TaskExecutionException(getName(), "market order " + child.getOrderId() + " cannot go from cancel state "
                        + child.getCancelState() + " to " + target);
            }
            LoadedOrders.remember(child);
            Order.OrderBuilder<?, ?> asked = child.toBuilder().rejectReason(null).transactTime(now);
            if (replace) {
                asked.cancelState(CancelState.PMOD).pendingPrice(values.price());
            } else {
                asked.cancelState(CancelState.PCXL);
            }
            Order saved = orders.saveAndFlush(asked.build());
            appender.appendOrderEvent(saved, replace ? Event.REPLACE_REQUEST : Event.CXL_REQUEST,
                    context.getCommand(), cause);
        }

        log.info("Fanned out the {} of client order {} v{} to {} market orders",
                replace ? "replace" : "cancel", client.getOrderId(), clientVersion, children.size());
        return TaskResult.success(getName(), (replace ? "replace" : "cancel") + " asked of " + children.size()
                + " market orders");
    }

    @Override
    public int getOrder() {
        return 600; // after the client's request is recorded, before any ripple
    }
}
