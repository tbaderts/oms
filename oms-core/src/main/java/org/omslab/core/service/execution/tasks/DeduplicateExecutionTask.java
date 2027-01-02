package org.omslab.core.service.execution.tasks;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.omslab.common.model.Execution;
import org.omslab.common.orchestration.Task;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.service.RepeatConflict;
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
 * <p>The same quantity and price are a repeat. Another quantity or price is a conflict (SPEC-0205): the
 * venue reports something that the OMS has not applied. A bust or correction leaves both on the stored
 * fill, so the original is still recognised after one.
 *
 * <p>A fill without an orderId or execId is passed on: {@code ValidateExecutionTask} names the
 * missing field.
 *
 * @see org.omslab.core.service.lifecycle.tasks.DeduplicateCommandTask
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

        Optional<Execution> applied =
                executionRepository.findByOrderIdAndExecId(execution.getOrderId(), execution.getExecId());
        if (applied.isPresent()) {
            String difference = difference(applied.get(), execution);
            if (!difference.isEmpty()) {
                RepeatConflict conflict = RepeatConflict.ofContent(
                        RepeatConflict.EXEC_ID, execution.getExecId(), execution.getOrderId(), difference);
                context.markConflict(conflict);
                return TaskResult.failed(getName(), conflict.reason());
            }
            String message = String.format(
                    "Execution already applied: orderId=%s, execId=%s", execution.getOrderId(), execution.getExecId());
            context.markAlreadyApplied(message);
            log.debug("Fill refused as a repeat: {}", message);
            return TaskResult.failed(getName(), message);
        }

        return TaskResult.success(getName(), "Execution " + execution.getExecId() + " not yet applied");
    }

    /** Whether a stored fill and a reported one with its execId have the same quantity and price. */
    public static boolean isSameFill(Execution applied, Execution reported) {
        return difference(applied, reported).isEmpty();
    }

    private static String difference(Execution applied, Execution reported) {
        List<String> changes = new ArrayList<>();
        addChange(changes, "lastQty", applied.getLastQty(), reported.getLastQty());
        addChange(changes, "lastPx", applied.getLastPx(), reported.getLastPx());
        return String.join(", ", changes);
    }

    private static void addChange(List<String> changes, String field, BigDecimal applied, BigDecimal reported) {
        boolean same = applied == null || reported == null ? applied == reported : applied.compareTo(reported) == 0;
        if (!same) {
            changes.add(field + " " + text(applied) + " -> " + text(reported));
        }
    }

    private static String text(BigDecimal value) {
        return value == null ? "none" : value.stripTrailingZeros().toPlainString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
