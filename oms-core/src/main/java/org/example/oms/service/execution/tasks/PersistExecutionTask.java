package org.example.oms.service.execution.tasks;

import java.util.function.Predicate;

import org.example.common.model.Execution;
import org.example.common.orchestration.ConditionalTask;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.ExecutionRepository;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Task that persists the execution report to the database.
 * 
 * <p>This task only executes if an execution is present in the context. The execution entity is
 * saved to the executions table with all fill details (lastQty, lastPx, cumQty, etc.).
 * 
 * <p>Precondition: Execution must be present in context
 */
@Component
@Slf4j
public class PersistExecutionTask implements ConditionalTask<OrderTaskContext> {

    private final ExecutionRepository executionRepository;

    public PersistExecutionTask(ExecutionRepository executionRepository) {
        this.executionRepository = executionRepository;
    }

    @Override
    public TaskResult execute(OrderTaskContext context) {
        log.debug("Persisting execution for context: {}", context.getContextId());

        Execution execution = context.getExecution();

        // A repeated fill never gets here: DeduplicateExecutionTask refuses it at the start of the
        // pipeline (SPEC-0135). The unique constraint on (order_id, exec_id) is the safety net.

        // Record the order's resulting position on the execution itself, the way a FIX
        // ExecutionReport carries CumQty(14) and LeavesQty(151). This makes the execution row
        // self-contained: consumers of the executions topic can render a fill without joining
        // against the orders topic, and the audit record stands on its own. AvgPx(6) likewise
        // (SPEC-0041).
        if (context.getCalculatedCumQty() != null && context.getCalculatedLeavesQty() != null) {
            execution =
                    execution.toBuilder()
                            .cumQty(context.getCalculatedCumQty())
                            .leavesQty(context.getCalculatedLeavesQty())
                            .avgPx(context.getCalculatedAvgPx())
                            .build();
            context.setExecution(execution);
        }

        // Persist execution to database
        Execution savedExecution = executionRepository.save(execution);

        log.debug(
                "Execution persisted successfully - execId={}, orderId={}, lastQty={}, lastPx={}",
                savedExecution.getExecId(),
                savedExecution.getOrderId(),
                savedExecution.getLastQty(),
                savedExecution.getLastPx());

        // Update context with persisted execution (with generated ID)
        context.setExecution(savedExecution);

        return TaskResult.success(
                getName(),
                String.format("Execution persisted with id=%d", savedExecution.getId()));
    }

    @Override
    public Predicate<OrderTaskContext> getPrecondition() {
        return OrderTaskContext::hasExecution;
    }

    @Override
    public String getSkipReason(OrderTaskContext context) {
        return "No execution present in context";
    }
}
