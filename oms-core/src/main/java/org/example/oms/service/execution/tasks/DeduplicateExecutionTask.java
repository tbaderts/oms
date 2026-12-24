package org.example.oms.service.execution.tasks;

import org.example.common.model.Execution;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.ExecutionRepository;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Refuses a fill the order has already applied, identified by its {@code (orderId, execId)}.
 *
 * <p>Kafka delivery is at-least-once and a venue may resend, so the same fill can arrive more than
 * once. Applying it twice would double-count cumQty and could drive the order to FILLED on half its
 * real volume.
 *
 * <p>It runs before the fill is validated (SPEC-0135): by the time a repeat arrives the order may be
 * FILLED or have no quantity left, and the state or quantity check would refuse it for a reason that
 * hides what it is. A repeat is acknowledged on Kafka; any other refused fill is kept for an
 * operator, so the two must be told apart whatever the order's state. The lookup runs under the
 * order's row lock, taken by the processor; the unique constraint on {@code (order_id, exec_id)}
 * stays as the safety net.
 *
 * <p>A fill without an orderId or execId is passed on: {@code ValidateExecutionTask} names the
 * missing field.
 *
 * @see org.example.oms.service.lifecycle.tasks.DeduplicateCommandTask
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class DeduplicateExecutionTask implements Task<OrderTaskContext> {

    private final ExecutionRepository executionRepository;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Execution execution = context.getExecution();
        if (execution == null || isBlank(execution.getOrderId()) || isBlank(execution.getExecId())) {
            return TaskResult.success(getName(), "No orderId or execId; left to validation");
        }

        if (executionRepository.existsByOrderIdAndExecId(execution.getOrderId(), execution.getExecId())) {
            String message = String.format(
                    "Execution already applied: orderId=%s, execId=%s", execution.getOrderId(), execution.getExecId());
            context.markAlreadyApplied(message);
            log.debug("Fill refused as a repeat: {}", message);
            return TaskResult.failed(getName(), message);
        }

        return TaskResult.success(getName(), "Execution " + execution.getExecId() + " not yet applied");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
