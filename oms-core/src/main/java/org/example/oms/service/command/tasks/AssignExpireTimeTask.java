package org.example.oms.service.command.tasks;

import java.time.Clock;
import java.time.Instant;

import org.example.common.model.Order;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.endofday.ExpireTimePolicy;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Sets the expire time of a new order from its time in force (SPEC-0089), so that every order says
 * when it may be expired. A GOOD_TILL_DATE order keeps the client's (validated earlier); any other
 * order's client value is replaced. Measured from when the command crossed the OMS boundary, or the
 * clock when that is not known.
 */
@Component
@RequiredArgsConstructor
public class AssignExpireTimeTask implements Task<OrderTaskContext> {

    private final ExpireTimePolicy expireTimePolicy;
    private final Clock clock;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Order order = context.getOrder();
        Instant receivedAt = context.getReceivedTime() != null ? context.getReceivedTime() : clock.instant();
        Instant expireTime = expireTimePolicy.expireTimeFor(order.getTimeInForce(), order.getExpireTime(), receivedAt);
        context.setOrder(order.toBuilder().expireTime(expireTime).build());
        return TaskResult.success(getName(), "Expire time " + expireTime);
    }

    @Override
    public int getOrder() {
        return 250; // after the id, before the state
    }
}
