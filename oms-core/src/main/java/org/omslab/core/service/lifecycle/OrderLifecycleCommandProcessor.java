package org.omslab.core.service.lifecycle;

import java.time.Instant;

import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.common.model.cmd.OrderCancelCmd;
import org.omslab.common.model.cmd.OrderCancelRejectCmd;
import org.omslab.common.model.cmd.OrderCancelRequestCmd;
import org.omslab.common.model.cmd.OrderCloseCmd;
import org.omslab.common.model.cmd.OrderExpireCmd;
import org.omslab.common.model.cmd.OrderRejectCmd;
import org.omslab.common.orchestration.TaskOrchestrator;
import org.omslab.common.orchestration.TaskOrchestrator.PipelineResult;
import org.omslab.common.orchestration.TaskPipeline;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.PipelineResults;
import org.omslab.core.service.ProcessorResult;
import org.omslab.core.service.command.tasks.CheckExpectedOrderVersionTask;
import org.omslab.core.service.command.tasks.PublishOrderEventTask;
import org.omslab.core.service.lifecycle.tasks.ApplyLifecycleActionTask;
import org.omslab.core.service.lifecycle.tasks.DeduplicateCommandTask;
import org.omslab.core.service.lifecycle.tasks.LoadOrderTask;
import org.omslab.core.service.lifecycle.tasks.SaveOrderTask;
import org.omslab.core.service.lifecycle.tasks.ValidateLifecycleActionTask;
import org.omslab.core.service.tree.FanOutToChildrenTask;
import org.omslab.core.service.tree.RippleToParentTask;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Processes the commands a market or a client sends against an existing order: reject, cancel,
 * cancel request and cancel reject.
 *
 * <p>All four share one pipeline (load → deduplicate → validate → apply → save → record event), driven by the
 * {@link LifecycleAction} table, so the rules sit in one place instead of four near-identical
 * processors.
 *
 * <p>A refusal (unknown order, action not allowed in the current state, or a duplicate delivery)
 * is a result, not an exception, and leaves no trace: the transaction is rolled back. An optimistic
 * locking conflict is rethrown, because retrying it can succeed. A task that fails with any other
 * exception is a fault, thrown as {@code PipelineFaultException} (SPEC-0134).
 *
 * @see <a href="file:///oms-knowledge-base/domain/concepts/order-lifecycle.md">Order Lifecycle</a>
 * @see <a href="file:///oms-knowledge-base/architecture/context/exchange-simulator.md">Exchange Simulator</a>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class OrderLifecycleCommandProcessor {

    private final TaskOrchestrator orchestrator;
    private final LoadOrderTask loadOrderTask;
    private final DeduplicateCommandTask deduplicateCommandTask;
    private final CheckExpectedOrderVersionTask checkExpectedOrderVersionTask;
    private final ValidateLifecycleActionTask validateLifecycleActionTask;
    private final ApplyLifecycleActionTask applyLifecycleActionTask;
    private final SaveOrderTask saveOrderTask;
    private final PublishOrderEventTask publishOrderEventTask;
    private final RippleToParentTask rippleToParentTask;
    private final FanOutToChildrenTask fanOutToChildrenTask;

    /**
     * Applies a lifecycle command.
     *
     * @param command one of the four lifecycle commands
     * @param receivedTime when the command crossed the OMS boundary; logged for diagnosis
     * @throws IllegalArgumentException if the command is not a lifecycle command
     * @throws OptimisticLockingFailureException if the order changed concurrently
     */
    @Transactional
    @Observed(name = "oms.order-lifecycle-processor.process")
    public ProcessorResult process(Command command, Instant receivedTime) {
        LifecycleAction action;
        String orderId;
        String text;
        ReplaceValues replaceValues = null;

        switch (command) {
            case OrderAcceptCmd cmd -> {
                action = LifecycleAction.ACCEPT;
                orderId = cmd.getOrderId();
                text = null;
            }
            case OrderRejectCmd cmd -> {
                action = LifecycleAction.REJECT;
                orderId = cmd.getOrderId();
                text = cmd.getText();
            }
            case OrderCancelCmd cmd -> {
                action = LifecycleAction.CANCEL;
                orderId = cmd.getOrderId();
                text = cmd.getText();
            }
            case OrderCancelRequestCmd cmd -> {
                action = LifecycleAction.CANCEL_REQUEST;
                orderId = cmd.getOrderId();
                text = null;
            }
            case OrderCancelRejectCmd cmd -> {
                action = LifecycleAction.CANCEL_REJECT;
                orderId = cmd.getOrderId();
                text = cmd.getText();
            }
            case OrderExpireCmd cmd -> {
                action = LifecycleAction.EXPIRE;
                orderId = cmd.getOrderId();
                text = cmd.getText();
            }
            case OrderCloseCmd cmd -> {
                action = LifecycleAction.CLOSE;
                orderId = cmd.getOrderId();
                text = cmd.getText();
            }
            case org.omslab.common.model.cmd.OrderReplaceRequestCmd cmd -> {
                action = LifecycleAction.REPLACE_REQUEST;
                orderId = cmd.getOrderId();
                text = null;
                replaceValues = new ReplaceValues(cmd.getOrderQty(), cmd.getPrice());
            }
            case org.omslab.common.model.cmd.OrderReplaceCmd cmd -> {
                action = LifecycleAction.REPLACE;
                orderId = cmd.getOrderId();
                text = cmd.getText();
            }
            default ->
                    throw new IllegalArgumentException(
                            "Not a lifecycle command: " + command.getClass().getName());
        }

        log.debug("Processing {} for orderId={}, receivedTime={}", action, orderId, receivedTime);

        OrderTaskContext context = new OrderTaskContext();
        context.setCommand(command);
        context.setLifecycleAction(action);
        context.setReceivedTime(receivedTime);
        context.put(LoadOrderTask.ORDER_ID, orderId);
        if (text != null) {
            context.put(ApplyLifecycleActionTask.REASON, text);
        }
        if (replaceValues != null) {
            context.put(ReplaceValues.KEY, replaceValues);
        }

        PipelineResult result = orchestrator.execute(pipeline(), context);

        if (!result.isSuccess()) {
            // A refusal is rolled back and answered; a fault is thrown on (SPEC-0134).
            PipelineResults.rollBackAndRethrowFault(result);
            log.debug("{} refused for orderId={}: {}", action, orderId, context.getErrorMessage());
            return ProcessorResult.builder()
                    .success(false)
                    .duplicate(PipelineResults.isDuplicate(result, context))
                    .orderId(orderId)
                    .action(action)
                    .errorMessage(errorMessage(context, result))
                    .build();
        }

        log.debug(
                "{} applied to orderId={}, state={}, cancelState={}",
                action,
                orderId,
                context.getOrder().getState(),
                context.getOrder().getCancelState());

        return ProcessorResult.builder()
                .success(true)
                .orderId(orderId)
                .resultId(orderId)
                .action(action)
                .orderVersion(context.<AppendedEvent>get(AppendedEvent.KEY)
                        .map(AppendedEvent::orderVersion).orElse(null))
                .order(context.getOrder())
                .build();
    }

    /** The OrderLifecyclePipeline, in the order its tasks run. The only place that order is declared. */
    public TaskPipeline<OrderTaskContext> pipeline() {
        return TaskPipeline.of("OrderLifecyclePipeline",
                loadOrderTask,
                deduplicateCommandTask,
                checkExpectedOrderVersionTask,
                validateLifecycleActionTask,
                applyLifecycleActionTask,
                saveOrderTask,
                publishOrderEventTask,
                fanOutToChildrenTask,
                rippleToParentTask);
    }

    private static String errorMessage(OrderTaskContext context, PipelineResult result) {
        return PipelineResults.refusalReason(result, context, "Lifecycle command failed");
    }
}
