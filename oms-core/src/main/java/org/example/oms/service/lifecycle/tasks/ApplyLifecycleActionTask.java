package org.example.oms.service.lifecycle.tasks;

import java.math.BigDecimal;
import java.time.Instant;

import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.lifecycle.LifecycleAction;
import org.example.oms.service.lifecycle.ReplaceValues;
import org.example.oms.service.notice.OrderNotices;
import org.example.oms.service.tree.FanOut;
import org.example.oms.service.sla.OrderSlaRecorder;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Applies a validated lifecycle action to the order: state, cancel state, open quantity, the
 * venue's reject reason and the action's notice (SPEC-0094). Executed quantity and the client's text are never touched; a cancelled order
 * keeps what it filled. An acknowledgement also stamps the market-ack SLA with the time the command
 * crossed the OMS boundary (SPEC-0046).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ApplyLifecycleActionTask implements Task<OrderTaskContext> {

    private final OrderSlaRecorder slaRecorder;

    /** Context key carrying the reason from the command, if any. */
    public static final String REASON = "reason";

    /** Width of {@code orders.reject_reason}. */
    static final int MAX_REASON_LENGTH = 255;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        LifecycleAction action = context.getLifecycleAction();
        Order order = context.getOrder();

        Instant now = Instant.now();
        Order.OrderBuilder<?, ?> builder = order.toBuilder().transactTime(now);

        if (action.getTargetState() != null) {
            builder.state(action.getTargetState());
        }
        if (action.getResultingCancelState() != null) {
            builder.cancelState(action.getResultingCancelState());
        }
        if (action.isClosesOpenQuantity()) {
            builder.leavesQty(BigDecimal.ZERO);
        }
        switch (action.getReasonEffect()) {
            // A refusal without a reason still replaces an older one: the field is the latest refusal.
            case SET ->
                    builder.rejectReason(
                            context.<String>get(REASON)
                                    .filter(reason -> !reason.isBlank())
                                    .map(ApplyLifecycleActionTask::truncate)
                                    .orElse(null));
            case CLEAR -> builder.rejectReason(null);
            case NONE -> {}
        }
        // The notice keeps the history rejectReason cannot: appended, never cleared (SPEC-0094).
        LifecycleAction.NoticeKind notice = action.getNotice();
        if (notice != null) {
            String text = context.<String>get(REASON).filter(reason -> !reason.isBlank()).orElse(notice.defaultText());
            builder.notices(OrderNotices.append(order.getNotices(), notice.type(), notice.severity(), text, now));
        }
        applyReplace(action, order, context, builder);

        Order updated = builder.build();
        if (action == LifecycleAction.ACCEPT) {
            // The ingress time, not now: reading the clock here would fold our own processing time
            // into a latency that describes the market.
            updated = slaRecorder.stampMarketAck(updated, context.getReceivedTime());
        }
        context.setOrder(updated);
        context.setTargetState(updated.getState());
        context.setEvent(action.getEvent());

        log.info(
                "Applied {} to order {}: state {} -> {}, cancelState {} -> {}, rejectReason={}, notice={}",
                action,
                order.getOrderId(),
                order.getState(),
                updated.getState(),
                order.getCancelState(),
                updated.getCancelState(),
                updated.getRejectReason(),
                notice != null ? notice.type() : null);

        return TaskResult.success(getName(), action + " applied to order " + order.getOrderId());
    }

    /**
     * What a replace does to the order (SPEC-0023):
     *
     * <ul>
     *   <li>REPLACE_REQUEST: the asked-for values become pending. On a client order fanning a price out
     *       to its market orders, a quantity in the same request applies at once and only the price is
     *       pending;
     *   <li>REPLACE: the pending values become the order's; leavesQty follows; cancelState is cleared;
     *   <li>REPLACE_CLIENT: the request's values become the client order's at once;
     *   <li>REPLACE_REJECT: the pending values are dropped.
     * </ul>
     *
     * A quantity down to what is filled leaves nothing open: a LIVE order is FILLED.
     */
    private static void applyReplace(
            LifecycleAction action, Order order, OrderTaskContext context, Order.OrderBuilder<?, ?> builder) {
        ReplaceValues values = context.<ReplaceValues>get(ReplaceValues.KEY).orElse(new ReplaceValues(null, null));
        switch (action) {
            case REPLACE_REQUEST -> {
                if (context.get(FanOut.KEY).isPresent()) {
                    if (values.orderQty() != null) {
                        replaceQuantity(order, values.orderQty(), builder);
                    }
                    builder.pendingOrderQty(null).pendingPrice(values.price());
                } else {
                    builder.pendingOrderQty(values.orderQty()).pendingPrice(values.price());
                }
            }
            case REPLACE -> {
                if (order.getPendingOrderQty() != null) {
                    replaceQuantity(order, order.getPendingOrderQty(), builder);
                }
                if (order.getPendingPrice() != null) {
                    builder.price(order.getPendingPrice());
                }
                builder.pendingOrderQty(null).pendingPrice(null).cancelState(null);
            }
            case REPLACE_CLIENT -> {
                if (values.orderQty() != null) {
                    replaceQuantity(order, values.orderQty(), builder);
                }
                if (values.price() != null) {
                    builder.price(values.price());
                }
            }
            case REPLACE_REJECT -> builder.pendingOrderQty(null).pendingPrice(null);
            default -> { }
        }
    }

    private static void replaceQuantity(Order order, BigDecimal orderQty, Order.OrderBuilder<?, ?> builder) {
        BigDecimal cumQty = order.getCumQty() != null ? order.getCumQty() : BigDecimal.ZERO;
        BigDecimal leavesQty = orderQty.subtract(cumQty);
        builder.orderQty(orderQty).leavesQty(leavesQty);
        if (leavesQty.signum() == 0 && order.getState() == State.LIVE) {
            builder.state(State.FILLED);
        }
    }

    private static String truncate(String reason) {
        return reason.length() <= MAX_REASON_LENGTH ? reason : reason.substring(0, MAX_REASON_LENGTH);
    }

    @Override
    public int getOrder() {
        return 300;
    }
}
