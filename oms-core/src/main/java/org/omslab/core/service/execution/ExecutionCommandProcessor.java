package org.omslab.core.service.execution;

import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.orchestration.TaskOrchestrator;
import org.omslab.common.orchestration.TaskOrchestrator.PipelineResult;
import org.omslab.common.orchestration.TaskPipeline;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.tree.TreeLock;
import org.omslab.core.service.PipelineResults;
import org.omslab.core.service.ProcessorResult;
import org.omslab.core.service.command.tasks.CheckExpectedOrderVersionTask;
import org.omslab.core.service.execution.tasks.CalculateOrderQuantitiesTask;
import org.omslab.core.service.execution.tasks.DeduplicateExecutionTask;
import org.omslab.core.service.execution.tasks.DetermineOrderStateTask;
import org.omslab.core.service.execution.tasks.PersistExecutionTask;
import org.omslab.core.service.execution.tasks.PublishExecutionEventTask;
import org.omslab.core.service.execution.tasks.StageOrderExecutionTask;
import org.omslab.core.service.execution.tasks.UpdateOrderTask;
import org.omslab.core.service.execution.tasks.ValidateExecutionTask;
import org.omslab.core.service.lifecycle.tasks.DeduplicateCommandTask;
import org.omslab.core.service.tree.RippleToParentTask;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Command processor for handling execution reports. Assembles and executes a task pipeline to
 * process order fills and update order state accordingly.
 *
 * <p>The execution pipeline runs these tasks, in the order {@link #pipeline()} declares:
 * <ol>
 *   <li>DeduplicateCommandTask - Refuses a command the order already applied</li>
 *   <li>DeduplicateExecutionTask - Refuses a fill whose execId the order already has (SPEC-0135)</li>
 *   <li>CheckExpectedOrderVersionTask - Refuses the command if its expected version does not match</li>
 *   <li>ValidateExecutionTask - Validates execution report fields</li>
 *   <li>CalculateOrderQuantitiesTask - Calculates cumQty, leavesQty</li>
 *   <li>DetermineOrderStateTask - Determines new order state</li>
 *   <li>PersistExecutionTask - Saves execution to database</li>
 *   <li>UpdateOrderTask - Updates order with new quantities and state</li>
 *   <li>PublishExecutionEventTask - Publishes event to outbox</li>
 *   <li>StageOrderExecutionTask - Stages the fill with its order for downstream systems (SPEC-0020)</li>
 *   <li>RippleToParentTask - Carries the fill up to the client order</li>
 * </ol>
 *
 * @see <a href="file:///oms-knowledge-base/domain/concepts/execution-reporting.md">Execution Reporting - Task Pipeline</a>
 * @see <a href="file:///oms-knowledge-base/domain/concepts/order-lifecycle.md">Order Lifecycle - State Transitions</a>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ExecutionCommandProcessor {

    private final TaskOrchestrator orchestrator;
    private final TreeLock treeLock;
    private final ValidateExecutionTask validateExecutionTask;
    private final DeduplicateCommandTask deduplicateCommandTask;
    private final DeduplicateExecutionTask deduplicateExecutionTask;
    private final CheckExpectedOrderVersionTask checkExpectedOrderVersionTask;
    private final CalculateOrderQuantitiesTask calculateOrderQuantitiesTask;
    private final DetermineOrderStateTask determineOrderStateTask;
    private final PersistExecutionTask persistExecutionTask;
    private final UpdateOrderTask updateOrderTask;
    private final PublishExecutionEventTask publishExecutionEventTask;
    private final StageOrderExecutionTask stageOrderExecutionTask;
    private final RippleToParentTask rippleToParentTask;

    /**
     * Applies a fill.
     *
     * @param execution the fill, mapped from the command
     * @param command the command that reported it; required, because the fill's event stores it and
     *     the command-less overload that let the log lose it is gone (SPEC-0046)
     */
    @Transactional
    @Observed(name = "oms.execution-processor.process")
    public ProcessorResult process(Execution execution, Command command) {
        java.util.Objects.requireNonNull(command, "A fill is always applied with the command that reported it");
        log.debug(
                "Processing execution report: orderId={}, execId={}, lastQty={}, lastPx={}",
                execution.getOrderId(),
                execution.getExecId(),
                execution.getLastQty(),
                execution.getLastPx());

        TreeLock.Locked locked = lockOrder(execution.getOrderId());
        Order order = locked.member();
        OrderTaskContext context = createContext(order, execution);
        // A detached copy: saving the change merges into the loaded instance, which would no longer show
        // the order as it was.
        context.put(TreeLock.ORIGINAL, order.toBuilder().build());
        if (locked.root() != null) {
            context.put(TreeLock.ROOT, locked.root());
        }
        context.setCommand(command);
        PipelineResult result = orchestrator.execute(pipeline(), context);

        logPipelineResult(result);

        // Without this the transaction commits whatever earlier tasks wrote. The concrete failure
        // this prevents: PersistExecutionTask succeeds, UpdateOrderTask throws, and the caller is
        // told the fill was rejected while the execution row sits committed against an order whose
        // quantities were never updated.
        if (!result.isSuccess()) {
            // Another command changed the order first: a retry, not a refusal (SPEC-0027). A task that
            // failed with any other exception is a fault, thrown on so the fill is retried or
            // dead-lettered rather than acknowledged as refused (SPEC-0134).
            PipelineResults.rollBackAndRethrowFault(result);
            log.debug(
                    "ExecutionProcessingPipeline refused orderId={}, execId={}, rolled back: {}",
                    execution.getOrderId(),
                    execution.getExecId(),
                    PipelineResults.refusalReason(result, context, "Execution processing failed"));
        }

        return createResult(result, context, execution);
    }

    /**
     * Loads the order under its row lock, as the lifecycle pipeline does (SPEC-0048): a concurrent
     * fill or lifecycle command on the same order waits for this one to commit, then applies on top,
     * instead of losing the race for the next version and failing. The version check stays as
     * the safety net. The tree's root is locked first (SPEC-0022), so a fill on a market order and any
     * other command on its client order or a sibling run one after the other.
     */
    private TreeLock.Locked lockOrder(String orderId) {
        // TreeLock remembers both as loaded, for the event's record of what this fill changes (SPEC-0049).
        return treeLock.lock(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Order not found for orderId: " + orderId));
    }

    private OrderTaskContext createContext(Order order, Execution execution) {
        OrderTaskContext context = new OrderTaskContext(order);
        context.setExecution(execution);
        context.putMetadata("processorType", "ExecutionCommandProcessor");
        context.putMetadata("orderId", order.getOrderId());
        context.putMetadata("execId", execution.getExecId());
        return context;
    }

    /** The ExecutionProcessingPipeline, in the order its tasks run. The only place that order is declared. */
    public TaskPipeline<OrderTaskContext> pipeline() {
        return TaskPipeline.of("ExecutionProcessingPipeline",
                deduplicateCommandTask,
                deduplicateExecutionTask,
                checkExpectedOrderVersionTask,
                validateExecutionTask,
                calculateOrderQuantitiesTask,
                determineOrderStateTask,
                persistExecutionTask,
                updateOrderTask,
                publishExecutionEventTask,
                stageOrderExecutionTask,
                rippleToParentTask);
    }

    private void logPipelineResult(PipelineResult result) {
        log.debug(
                "Pipeline execution completed - Success: {}, Duration: {}ms, Tasks: {}, "
                        + "Succeeded: {}, Failed: {}, Skipped: {}",
                result.isSuccess(),
                result.getExecutionTime().toMillis(),
                result.getTaskResults().size(),
                result.getSuccessCount(),
                result.getFailedCount(),
                result.getSkippedCount());
    }

    private ProcessorResult createResult(
            PipelineResult result, OrderTaskContext context, Execution reported) {
        if (!result.isSuccess()) {
            return ProcessorResult.builder()
                    .success(false)
                    .duplicate(PipelineResults.isDuplicate(result, context))
                    .alreadyApplied(context.isAlreadyApplied())
                    // The order the command names.
                    .orderId(reported.getOrderId())
                    .errorMessage(PipelineResults.refusalReason(result, context, "Execution processing failed"))
                    .build();
        }
        return ProcessorResult.builder()
                .success(true)
                .orderId(context.getOrder().getOrderId())
                .resultId(context.getExecution().getExecId())
                .orderVersion(context.<AppendedEvent>get(AppendedEvent.KEY)
                        .map(AppendedEvent::orderVersion).orElse(null))
                .order(context.getOrder())
                .execution(context.getExecution())
                .build();
    }
}
