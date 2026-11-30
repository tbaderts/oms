package org.example.oms.service.execution;

import java.time.Instant;

import org.example.common.model.Order;
import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.ExecutionBustCmd;
import org.example.common.model.cmd.ExecutionCorrectCmd;
import org.example.common.model.cmd.ExecutionWhackCmd;
import org.example.common.orchestration.TaskOrchestrator;
import org.example.common.orchestration.TaskOrchestrator.PipelineResult;
import org.example.common.orchestration.TaskPipeline;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.PipelineResults;
import org.example.oms.service.command.tasks.CheckExpectedVersionTask;
import org.example.oms.service.execution.tasks.ApplyExecutionLifecycleTask;
import org.example.oms.service.execution.tasks.ProjectTask;
import org.example.oms.service.execution.tasks.RecordExecutionLifecycleTask;
import org.example.oms.service.execution.tasks.ValidateExecutionLifecycleTask;
import org.example.oms.service.lifecycle.tasks.DeduplicateCommandTask;
import org.example.oms.service.tree.RippleToParentTask;
import org.example.oms.service.tree.TreeLock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.micrometer.observation.annotation.Observed;
import lombok.Builder;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Processes a bust, whack or correction of one execution of an order (SPEC-0030), with one pipeline
 * beside the fill and lifecycle pipelines: lock the tree's root → deduplicate → expected version →
 * validate → recompute the order → record the event → project → ripple to the client order.
 *
 * <p>A refusal (no orderId, unknown order or execution, an execution no longer applied, an unsound
 * correction, a duplicate delivery) is a result, rolled back, with its reason. A lost race for the next
 * event version is rethrown, because retrying it can succeed.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ExecutionLifecycleCommandProcessor {

    private final TaskOrchestrator orchestrator;
    private final TreeLock treeLock;
    private final DeduplicateCommandTask deduplicateCommandTask;
    private final CheckExpectedVersionTask checkExpectedVersionTask;
    private final ValidateExecutionLifecycleTask validateTask;
    private final ApplyExecutionLifecycleTask applyTask;
    private final RecordExecutionLifecycleTask recordTask;
    private final ProjectTask projectTask;
    private final RippleToParentTask rippleToParentTask;

    /** Whether this processor handles the given command type. */
    public static boolean supports(Command command) {
        return command instanceof ExecutionBustCmd
                || command instanceof ExecutionWhackCmd
                || command instanceof ExecutionCorrectCmd;
    }

    /** The order a command addresses, or null. */
    public static String orderIdOf(Command command) {
        return switch (command) {
            case ExecutionBustCmd cmd -> cmd.getOrderId();
            case ExecutionWhackCmd cmd -> cmd.getOrderId();
            case ExecutionCorrectCmd cmd -> cmd.getOrderId();
            case null, default -> null;
        };
    }

    @Transactional
    @Observed(name = "oms.execution-lifecycle-processor.process")
    public ExecutionLifecycleResult process(Command command, Instant receivedTime) {
        ExecutionLifecycleAction action;
        String execId;
        ExecutionCorrection correction = null;
        switch (command) {
            case ExecutionBustCmd cmd -> {
                action = ExecutionLifecycleAction.BUST;
                execId = cmd.getExecutionId();
            }
            case ExecutionWhackCmd cmd -> {
                action = ExecutionLifecycleAction.WHACK;
                execId = cmd.getExecutionId();
            }
            case ExecutionCorrectCmd cmd -> {
                action = ExecutionLifecycleAction.CORRECT;
                execId = cmd.getExecRefId();
                correction = new ExecutionCorrection(cmd.getExecId(), cmd.getLastQty(), cmd.getLastPx(),
                        cmd.getTransactTime() != null ? cmd.getTransactTime().toInstant() : null);
            }
            default -> throw new IllegalArgumentException("Not an execution lifecycle command: " + command.getClass().getName());
        }
        String orderId = orderIdOf(command);
        log.info("Processing {} of execution {} on order {}, receivedTime={}", action, execId, orderId, receivedTime);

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

        PipelineResult result = orchestrator.execute(buildPipeline(), context);
        if (!result.isSuccess()) {
            markRollbackOnly();
            PipelineResults.rethrowConcurrencyFailure(result);
            String reason = PipelineResults.refusalReason(result, context, action + " failed");
            log.warn("{} of execution {} refused for order {}: {}", action, execId, orderId, reason);
            return ExecutionLifecycleResult.builder()
                    .success(false)
                    .duplicate(PipelineResults.isDuplicate(result, context))
                    .orderId(orderId)
                    .execId(execId)
                    .action(action)
                    .errorMessage(reason)
                    .build();
        }

        String resultExecId = correction != null ? correction.execId() : execId;
        return ExecutionLifecycleResult.builder()
                .success(true)
                .orderId(orderId)
                .execId(resultExecId)
                .action(action)
                .eventVersion(context.getOrDefault("eventVersion", null))
                .build();
    }

    private TaskPipeline<OrderTaskContext> buildPipeline() {
        return TaskPipeline.<OrderTaskContext>builder("ExecutionLifecyclePipeline")
                .addTask(deduplicateCommandTask)
                .addTask(checkExpectedVersionTask)
                .addTask(validateTask)
                .addTask(applyTask)
                .addTask(recordTask)
                .addTask(projectTask)
                .addTask(rippleToParentTask)
                .sortByOrder(true)
                .stopOnFailure(true)
                .build();
    }

    private static ExecutionLifecycleResult refused(
            String orderId, String execId, ExecutionLifecycleAction action, String reason) {
        log.warn("{} of execution {} refused for order {}: {}", action, execId, orderId, reason);
        return ExecutionLifecycleResult.builder()
                .success(false)
                .orderId(orderId)
                .execId(execId)
                .action(action)
                .errorMessage(reason)
                .build();
    }

    /** Rolls back whatever earlier tasks wrote; a refused command must leave no trace. */
    private static void markRollbackOnly() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        }
    }

    @Builder
    @Getter
    public static class ExecutionLifecycleResult {
        private final boolean success;
        /** Refused because the order already applied the command's commandId. */
        private final boolean duplicate;
        private final String orderId;
        /** The execution taken off, or the correcting execution for a correction. */
        private final String execId;
        private final ExecutionLifecycleAction action;
        private final Long eventVersion;
        private final String errorMessage;
    }
}
