package org.example.oms.service.command;

import java.time.Instant;

import org.example.common.model.Order;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.orchestration.TaskOrchestrator;
import org.example.common.orchestration.TaskOrchestrator.PipelineResult;
import org.example.common.orchestration.TaskPipeline;
import org.example.oms.mapper.OrderMapper;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.PipelineResults;
import org.example.oms.service.command.tasks.AssignOrderIdTask;
import org.example.oms.service.command.tasks.PersistOrderTask;
import org.example.oms.service.command.tasks.PublishOrderEventTask;
import org.example.oms.service.command.tasks.SetOrderStateTask;
import org.example.oms.service.command.tasks.ValidateOrderTask;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Command processor for handling OrderCreateCmd. Assembles and executes a task pipeline to process
 * new order creation requests.
 *
 * <p>The order creation pipeline consists of 6 ordered tasks:
 * <ol>
 *   <li>ValidateOrderTask - Validates order fields and business rules</li>
 *   <li>AssignOrderIdTask - Assigns unique orderId</li>
 *   <li>AssignExpireTimeTask - Sets expireTime from the time in force (SPEC-0089)</li>
 *   <li>SetOrderStateTask - Sets initial order state (NEW)</li>
 *   <li>PersistOrderTask - Saves order to database</li>
 *   <li>PublishOrderEventTask - Publishes event to outbox</li>
 * </ol>
 *
 * @see <a href="file:///oms-knowledge-base/domain/concepts/order-lifecycle.md">Order Lifecycle - State Machine</a>
 * @see <a href="file:///oms-knowledge-base/framework/validation-engine.md">Validation Rules - Order Validation</a>
 * @see <a href="file:///oms-knowledge-base/architecture/patterns/contract-first-codegen.md">Contract-first Code Generation</a>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class OrderCreateCommandProcessor {

    private final TaskOrchestrator orchestrator;
    private final OrderMapper orderMapper;
    private final ValidateOrderTask validateOrderTask;
    private final AssignOrderIdTask assignOrderIdTask;
    private final org.example.oms.service.command.tasks.AssignExpireTimeTask assignExpireTimeTask;
    private final SetOrderStateTask setOrderStateTask;
    private final org.example.oms.service.command.tasks.CheckExpectedVersionTask checkExpectedVersionTask;
    private final PersistOrderTask persistOrderTask;
    private final PublishOrderEventTask publishOrderEventTask;

    /**
     * Processes an order creation command.
     *
     * @param command the command to process
     * @param receivedTime when the command crossed the OMS boundary, for SLA measurement. Callers
     *     that cannot observe the boundary may pass {@code null}, in which case the order carries no
     *     ingress checkpoint and contributes to no latency metric — a gap in the data rather than a
     *     wrong number.
     */
    @Transactional
    @Observed(name = "oms.order-create-processor.process")
    public OrderCreateResult process(OrderCreateCmd command, Instant receivedTime) {
        log.info("Processing OrderCreateCmd: {}", command.getOrder().getClOrdId());

        OrderTaskContext context = createContext(command);
        context.setReceivedTime(receivedTime);
        TaskPipeline<OrderTaskContext> pipeline = buildPipeline();
        PipelineResult result = orchestrator.execute(pipeline, context);

        logPipelineResult(result);

        // The orchestrator converts every task failure into a result rather than an exception, so
        // without this the transaction would commit whatever the earlier tasks already wrote and
        // still report failure to the caller. A rejected command must leave no trace.
        if (!result.isSuccess()) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.warn(
                    "OrderCreationPipeline failed for clOrdId={}, rolling back: {}",
                    command.getOrder().getClOrdId(),
                    context.getErrorMessage());
        }

        return createResult(result, context);
    }

    private OrderTaskContext createContext(OrderCreateCmd command) {
        Order order = orderMapper.toOrder(command.getOrder());
        OrderTaskContext context = new OrderTaskContext(order);
        context.setCommand(command);
        context.putMetadata("commandType", "OrderCreateCmd");
        context.putMetadata("commandVersion", command.getVersion());
        return context;
    }

    private TaskPipeline<OrderTaskContext> buildPipeline() {
        return TaskPipeline.<OrderTaskContext>builder("OrderCreationPipeline")
                .addTask(checkExpectedVersionTask)
                .addTask(validateOrderTask)
                .addTask(assignOrderIdTask)
                .addTask(assignExpireTimeTask)
                .addTask(setOrderStateTask)
                .addTask(persistOrderTask)
                .addTask(publishOrderEventTask)
                .sortByOrder(true)
                .stopOnFailure(true)
                .build();
    }

    private void logPipelineResult(PipelineResult result) {
        log.info(
                "Pipeline execution completed - Success: {}, Duration: {}ms, Tasks: {}, "
                        + "Succeeded: {}, Failed: {}, Skipped: {}",
                result.isSuccess(),
                result.getExecutionTime().toMillis(),
                result.getTaskResults().size(),
                result.getSuccessCount(),
                result.getFailedCount(),
                result.getSkippedCount());

        result.getTaskResults()
                .forEach(
                        taskResult ->
                                log.debug(
                                        "Task: {}, Status: {}, Message: {}",
                                        taskResult.getTaskName(),
                                        taskResult.getStatus(),
                                        taskResult.getMessage()));
    }

    private OrderCreateResult createResult(
            PipelineResult pipelineResult, OrderTaskContext context) {
        return OrderCreateResult.builder()
                .success(pipelineResult.isSuccess())
                .duplicate(!pipelineResult.isSuccess() && PipelineResults.isDuplicate(pipelineResult, context))
                .eventVersion(context.getOrDefault("eventVersion", null))
                .order(context.getOrder())
                .orderId(context.getOrder() != null ? context.getOrder().getOrderId() : null)
                .errorMessage(pipelineResult.isSuccess() ? null : PipelineResults.refusalReason(pipelineResult, context, null))
                .executionTimeMs(pipelineResult.getExecutionTime().toMillis())
                .tasksExecuted(pipelineResult.getTaskResults().size())
                .tasksSucceeded((int) pipelineResult.getSuccessCount())
                .tasksFailed((int) pipelineResult.getFailedCount())
                .tasksSkipped((int) pipelineResult.getSkippedCount())
                .build();
    }

    @lombok.Builder
    @lombok.Getter
    public static class OrderCreateResult {
        private final boolean success;
        /** Refused because the commandId was already applied (SPEC-0046). */
        private final boolean duplicate;
        /** The version of the NEW_ORDER event, when applied. */
        private final Long eventVersion;
        private final Order order;
        private final String orderId;
        private final String errorMessage;
        private final long executionTimeMs;
        private final int tasksExecuted;
        private final int tasksSucceeded;
        private final int tasksFailed;
        private final int tasksSkipped;
    }
}
