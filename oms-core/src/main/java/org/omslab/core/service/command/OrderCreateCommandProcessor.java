package org.omslab.core.service.command;

import java.time.Instant;

import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.orchestration.TaskOrchestrator;
import org.omslab.common.orchestration.TaskOrchestrator.PipelineResult;
import org.omslab.common.orchestration.TaskPipeline;
import org.omslab.core.mapper.OrderMapper;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.PipelineResults;
import org.omslab.core.service.ProcessorResult;
import org.omslab.core.service.command.tasks.AssignExpireTimeTask;
import org.omslab.core.service.command.tasks.AssignOrderIdTask;
import org.omslab.core.service.command.tasks.CheckExpectedOrderVersionTask;
import org.omslab.core.service.command.tasks.PersistOrderTask;
import org.omslab.core.service.command.tasks.PublishOrderEventTask;
import org.omslab.core.service.command.tasks.SetOrderStateTask;
import org.omslab.core.service.command.tasks.ValidateOrderTask;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Command processor for handling OrderCreateCmd. Assembles and executes a task pipeline to process
 * new order creation requests.
 *
 * <p>The order creation pipeline runs these tasks, in the order {@link #pipeline()} declares:
 * <ol>
 *   <li>CheckExpectedOrderVersionTask - Refuses the command if its expected version does not match</li>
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
    private final AssignExpireTimeTask assignExpireTimeTask;
    private final SetOrderStateTask setOrderStateTask;
    private final CheckExpectedOrderVersionTask checkExpectedOrderVersionTask;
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
    public ProcessorResult process(OrderCreateCmd command, Instant receivedTime) {
        log.debug("Processing OrderCreateCmd: {}", command.getOrder().getClOrdId());

        OrderTaskContext context = createContext(command);
        context.setReceivedTime(receivedTime);
        PipelineResult result = orchestrator.execute(pipeline(), context);

        logPipelineResult(result);

        // The orchestrator returns a task's failure as a result, so without the rollback the
        // transaction would commit whatever the earlier tasks already wrote and still report failure
        // to the caller. A refused command must leave no trace. A fault (a task that failed with an
        // exception) is thrown on from here, for the caller to answer 500 or retry (SPEC-0134).
        if (!result.isSuccess()) {
            PipelineResults.rollBackAndRethrowFault(result);
            log.debug(
                    "OrderCreationPipeline refused clOrdId={}, rolled back: {}",
                    command.getOrder().getClOrdId(),
                    PipelineResults.refusalReason(result, context, null));
        }

        return createResult(result, context);
    }

    private OrderTaskContext createContext(OrderCreateCmd command) {
        Order order = orderMapper.toOrder(command.getOrder());
        OrderTaskContext context = new OrderTaskContext(order);
        context.setCommand(command);
        context.putMetadata("commandType", "OrderCreateCmd");
        context.putMetadata("apiVersion", command.getApiVersion());
        return context;
    }

    /** The OrderCreationPipeline, in the order its tasks run. The only place that order is declared. */
    public TaskPipeline<OrderTaskContext> pipeline() {
        return TaskPipeline.of("OrderCreationPipeline",
                checkExpectedOrderVersionTask,
                validateOrderTask,
                assignOrderIdTask,
                assignExpireTimeTask,
                setOrderStateTask,
                persistOrderTask,
                publishOrderEventTask);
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

        result.getTaskResults()
                .forEach(
                        taskResult ->
                                log.debug(
                                        "Task: {}, Status: {}, Message: {}",
                                        taskResult.getTaskName(),
                                        taskResult.getStatus(),
                                        taskResult.getMessage()));
    }

    private ProcessorResult createResult(
            PipelineResult pipelineResult, OrderTaskContext context) {
        if (!pipelineResult.isSuccess()) {
            // A refused create never got an order: the id assigned in the pipeline was rolled back.
            return ProcessorResult.builder()
                    .success(false)
                    .duplicate(PipelineResults.isDuplicate(pipelineResult, context))
                    .errorMessage(PipelineResults.refusalReason(pipelineResult, context, null))
                    .build();
        }
        String orderId = context.getOrder().getOrderId();
        return ProcessorResult.builder()
                .success(true)
                .orderId(orderId)
                .resultId(orderId)
                .orderVersion(context.<AppendedEvent>get(AppendedEvent.KEY)
                        .map(AppendedEvent::orderVersion).orElse(null))
                .order(context.getOrder())
                .build();
    }
}
