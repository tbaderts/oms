package org.example.oms.service.execution.tasks;

import java.time.Instant;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskExecutionException;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.OrderEventAppender;
import org.example.oms.service.execution.ExecutionCorrection;
import org.example.oms.service.execution.ExecutionLifecycleAction;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Records the bust, whack or correction (SPEC-0030): the order event naming the execution taken off,
 * its status, the correcting execution, and the record on {@code oms_executions}
 * ({@link OrderEventAppender#recordExecutionLifecycle}). The record execution is left in the context for
 * {@code ProjectTask}, which stages the {@code OrderExecution}.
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
        context.put("eventVersion", recorded.version());
        context.setExecution(recorded.record());
        context.setEvent(action.getEvent());

        log.info("Recorded {} v{} for order {}, execution {}", action.getEvent(), recorded.version(),
                order.getOrderId(), target.getExecId());
        return TaskResult.success(getName(), String.format("%s v%d recorded for order %s, execution %s",
                action.getEvent(), recorded.version(), order.getOrderId(), target.getExecId()));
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

    @Override
    public int getOrder() {
        return 500;
    }
}
