package org.omslab.core.service.execution.tasks;

import java.time.Instant;

import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.orchestration.Task;
import org.omslab.common.orchestration.TaskExecutionException;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.OrderEventAppender;
import org.omslab.core.service.execution.ExecutionCorrection;
import org.omslab.core.service.execution.ExecutionLifecycleAction;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Records the bust, whack or correction (SPEC-0030): the order event naming the execution taken off,
 * its status, the correcting execution, and the record on {@code oms_executions}
 * ({@link OrderEventAppender#recordExecutionLifecycle}). The record execution is left in the context for
 * {@link StageOrderExecutionTask}, which stages the {@code OrderExecution}.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class RecordExecutionLifecycleTask implements Task<OrderTaskContext> {

    private final OrderEventAppender appender;

    @Override
    public TaskResult execute(OrderTaskContext context) throws TaskExecutionException {
        Order order = context.getOrder();
        ExecutionLifecycleAction action = context.<ExecutionLifecycleAction>get(ExecutionLifecycleAction.KEY).orElseThrow();
        Execution target = context.<Execution>get(ExecutionLifecycleAction.TARGET).orElseThrow();
        Execution correcting = context.<ExecutionCorrection>get(ExecutionCorrection.KEY)
                .map(correction -> correctingExecution(target, correction))
                .orElse(null);

        OrderEventAppender.LifecycleRecord recorded = appender.recordExecutionLifecycle(
                order, target.getExecId(), action.getEvent(), context.getCommand(), correcting);
        long version = recorded.event().orderVersion();
        context.put(AppendedEvent.KEY, recorded.event());
        context.setExecution(recorded.record());
        context.setEvent(action.getEvent());

        log.debug("Recorded {} v{} for order {}, execution {}", action.getEvent(), version,
                order.getOrderId(), target.getExecId());
        return TaskResult.success(getName(), String.format("%s v%d recorded for order %s, execution %s",
                action.getEvent(), version, order.getOrderId(), target.getExecId()));
    }

    /** The correcting execution: the corrected values, the rest as the venue reported the original. */
    static Execution correctingExecution(Execution target, ExecutionCorrection correction) {
        return Execution.builder()
                .orderId(target.getOrderId())
                .execId(correction.execId())
                .lastQty(correction.lastQty())
                .lastPx(correction.lastPx())
                .transactTime(correction.transactTime() != null ? correction.transactTime() : Instant.now())
                .lastMkt(target.getLastMkt())
                .lastCapacity(target.getLastCapacity())
                .symbol(target.getSymbol())
                .securityId(target.getSecurityId())
                .securityIdSource(target.getSecurityIdSource())
                .build();
    }
}
