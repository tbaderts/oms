package org.omslab.core.service.execution;

import java.time.Instant;

import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.ExecutionBustCmd;
import org.omslab.common.model.cmd.ExecutionCorrectCmd;
import org.omslab.common.model.cmd.ExecutionWhackCmd;
import org.omslab.common.orchestration.TaskOrchestrator;
import org.omslab.common.orchestration.TaskOrchestrator.PipelineResult;
import org.omslab.common.orchestration.TaskPipeline;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.PipelineResults;
import org.omslab.core.service.ProcessorResult;
import org.omslab.core.service.command.tasks.CheckExpectedOrderVersionTask;
import org.omslab.core.service.execution.tasks.ApplyExecutionLifecycleTask;
import org.omslab.core.service.execution.tasks.RecordExecutionLifecycleTask;
import org.omslab.core.service.execution.tasks.StageOrderExecutionTask;
import org.omslab.core.service.execution.tasks.ValidateExecutionLifecycleTask;
import org.omslab.core.service.lifecycle.tasks.DeduplicateCommandTask;
import org.omslab.core.service.tree.RippleToParentTask;
import org.omslab.core.service.tree.TreeLock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Processes a bust, whack or correction of one execution of an order (SPEC-0030), with one pipeline
 * beside the fill and lifecycle pipelines: lock the tree's root → deduplicate → expected version →
 * validate → recompute the order → record the event → stage the {@code OrderExecution} → ripple to
 * the client order.
 *
 * <p>A refusal (no orderId, unknown order or execution, an execution no longer applied, an unsound
 * correction, a duplicate delivery) is a result, rolled back, with its reason. A lost race for the next
 * order version is rethrown, because retrying it can succeed. A task that fails with any other
 * exception is a fault, thrown as {@code PipelineFaultException} (SPEC-0134).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ExecutionLifecycleCommandProcessor {

    private final TaskOrchestrator orchestrator;
    private final TreeLock treeLock;
    private final DeduplicateCommandTask deduplicateCommandTask;
    private final CheckExpectedOrderVersionTask checkExpectedOrderVersionTask;
    private final ValidateExecutionLifecycleTask validateTask;
    private final ApplyExecutionLifecycleTask applyTask;
    private final RecordExecutionLifecycleTask recordTask;
    private final StageOrderExecutionTask stageOrderExecutionTask;
    private final RippleToParentTask rippleToParentTask;

    @Transactional
    @Observed(name = "oms.execution-lifecycle-processor.process")
    public ProcessorResult process(Command command, Instant receivedTime) {
        ExecutionLifecycleAction action;
        String orderId;
        String execId;
        ExecutionCorrection correction = null;
        switch (command) {
            case ExecutionBustCmd cmd -> {
                action = ExecutionLifecycleAction.BUST;
                orderId = cmd.getOrderId();
                execId = cmd.getExecutionId();
            }
            case ExecutionWhackCmd cmd -> {
                action = ExecutionLifecycleAction.WHACK;
                orderId = cmd.getOrderId();
                execId = cmd.getExecutionId();
            }
            case ExecutionCorrectCmd cmd -> {
                action = ExecutionLifecycleAction.CORRECT;
                orderId = cmd.getOrderId();
                execId = cmd.getExecRefId();
                correction = new ExecutionCorrection(cmd.getExecId(), cmd.getLastQty(), cmd.getLastPx(),
                        cmd.getTransactTime() != null ? cmd.getTransactTime().toInstant() : null);
            }
            default -> throw new IllegalArgumentException("Not an execution lifecycle command: " + command.getClass().getName());
        }
        log.debug("Processing {} of execution {} on order {}, receivedTime={}", action, execId, orderId, receivedTime);

        if (orderId == null || orderId.isBlank()) {
            return refused(orderId, execId, action, "orderId is required to name the execution");
        }
        TreeLock.Locked locked = treeLock.lock(orderId).orElse(null);
        if (locked == null) {
            return refused(orderId, execId, action, "Order not found: " + orderId);
        }

        Order order = locked.member();
        OrderTaskContext context = new OrderTaskContext(order);
        context.setCommand(command);
        context.setReceivedTime(receivedTime);
        context.setEvent(action.getEvent());
        context.put(ExecutionLifecycleAction.KEY, action);
        if (execId != null) {
            context.put(ExecutionLifecycleAction.EXEC_ID, execId);
        }
        if (correction != null) {
            context.put(ExecutionCorrection.KEY, correction);
        }
        // A detached copy, as the fill pipeline keeps, for the ripple's before-and-after.
        context.put(TreeLock.ORIGINAL, order.toBuilder().build());
        if (locked.root() != null) {
            context.put(TreeLock.ROOT, locked.root());
        }

        PipelineResult result = orchestrator.execute(pipeline(), context);
        if (!result.isSuccess()) {
            // A refusal is rolled back and answered; a fault is thrown on (SPEC-0134).
            PipelineResults.rollBackAndRethrowFault(result);
            String reason = PipelineResults.refusalReason(result, context, action + " failed");
            log.debug("{} of execution {} refused for order {}: {}", action, execId, orderId, reason);
            return ProcessorResult.builder()
                    .success(false)
                    .duplicate(PipelineResults.isDuplicate(result, context))
                    .orderId(orderId)
                    .resultId(execId)
                    .action(action)
                    .errorMessage(reason)
                    .build();
        }

        String resultExecId = correction != null ? correction.execId() : execId;
        return ProcessorResult.builder()
                .success(true)
                .orderId(orderId)
                .resultId(resultExecId)
                .action(action)
                .orderVersion(context.<AppendedEvent>get(AppendedEvent.KEY)
                        .map(AppendedEvent::orderVersion).orElse(null))
                .order(context.getOrder())
                .build();
    }

    /** The ExecutionLifecyclePipeline, in the order its tasks run. The only place that order is declared. */
    public TaskPipeline<OrderTaskContext> pipeline() {
        return TaskPipeline.of("ExecutionLifecyclePipeline",
                deduplicateCommandTask,
                checkExpectedOrderVersionTask,
                validateTask,
                applyTask,
                recordTask,
                stageOrderExecutionTask,
                rippleToParentTask);
    }

    private static ProcessorResult refused(
            String orderId, String execId, ExecutionLifecycleAction action, String reason) {
        log.debug("{} of execution {} refused for order {}: {}", action, execId, orderId, reason);
        return ProcessorResult.builder()
                .success(false)
                .orderId(orderId)
                .resultId(execId)
                .action(action)
                .errorMessage(reason)
                .build();
    }
}
