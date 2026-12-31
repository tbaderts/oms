package org.omslab.core.service.place;

import java.time.Instant;

import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.OrderPlaceCmd;
import org.omslab.common.orchestration.TaskOrchestrator.PipelineResult;
import org.omslab.common.orchestration.TaskOrchestrator;
import org.omslab.common.orchestration.TaskPipeline;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.PipelineResults;
import org.omslab.core.service.ProcessorResult;
import org.omslab.core.service.command.tasks.CheckExpectedOrderVersionTask;
import org.omslab.core.service.command.tasks.PersistOrderTask;
import org.omslab.core.service.command.tasks.PublishOrderEventTask;
import org.omslab.core.service.command.tasks.SetOrderStateTask;
import org.omslab.core.service.lifecycle.tasks.DeduplicateCommandTask;
import org.omslab.core.service.place.tasks.BuildMarketOrderTask;
import org.omslab.core.service.place.tasks.PlaceOrderTask;
import org.omslab.core.service.place.tasks.RecordPlacementTask;
import org.omslab.core.service.place.tasks.ValidatePlacementTask;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Places a market order for part of a client order (OrderPlaceCmd, SPEC-0022), in one transaction:
 *
 * <ol>
 *   <li>{@link PlaceOrderTask}: lock the client order, root first;
 *   <li>{@code DeduplicateCommandTask}: a redelivered placement is a duplicate (409), even after the
 *       first one used up the unplaced quantity (design D15);
 *   <li>{@link CheckExpectedOrderVersionTask}: the client's version, when the command names one;
 *   <li>{@link ValidatePlacementTask}: a LIVE client order, a positive quantity within the unplaced;
 *   <li>{@link BuildMarketOrderTask}: the market order, now the context's order;
 *   <li>{@link SetOrderStateTask}, {@link PersistOrderTask}, {@link PublishOrderEventTask}: as for any
 *       new market order: UNACK, saved, NEW_ORDER recorded and staged for the venue;
 *   <li>{@link RecordPlacementTask}: the client's placeQty and its PLACE event.
 * </ol>
 *
 * A refused or failed placement rolls back entirely: no market order, no change to the client.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class OrderPlaceCommandProcessor {

    private final TaskOrchestrator orchestrator;
    private final PlaceOrderTask placeOrderTask;
    private final DeduplicateCommandTask deduplicateCommandTask;
    private final CheckExpectedOrderVersionTask checkExpectedOrderVersionTask;
    private final ValidatePlacementTask validatePlacementTask;
    private final BuildMarketOrderTask buildMarketOrderTask;
    private final SetOrderStateTask setOrderStateTask;
    private final PersistOrderTask persistOrderTask;
    private final PublishOrderEventTask publishOrderEventTask;
    private final RecordPlacementTask recordPlacementTask;

    @Transactional
    @Observed(name = "oms.order-place-processor.process")
    public ProcessorResult process(OrderPlaceCmd command, Instant receivedTime) {
        log.debug("Processing OrderPlaceCmd: {} of client order {}", command.getOrderQty(), command.getOrderId());

        OrderTaskContext context = new OrderTaskContext();
        context.setCommand(command);
        context.setReceivedTime(receivedTime);
        PipelineResult result = orchestrator.execute(pipeline(), context);

        if (!result.isSuccess()) {
            // A refusal is rolled back and answered; a fault is thrown on (SPEC-0134).
            PipelineResults.rollBackAndRethrowFault(result);
            String reason = PipelineResults.refusalReason(result, context, "Placement failed");
            log.debug("OrderPlaceCmd refused for client order {}: {}", command.getOrderId(), reason);
            return ProcessorResult.builder()
                    .success(false)
                    .duplicate(PipelineResults.isDuplicate(result, context))
                    .notFound(context.<Boolean>get(PlaceOrderTask.NOT_FOUND).orElse(false))
                    .orderId(command.getOrderId())
                    .errorMessage(reason)
                    .build();
        }

        String marketOrderId = context.getOrder().getOrderId();
        log.debug("Placed market order {} for {} of client order {}", marketOrderId, command.getOrderQty(), command.getOrderId());
        return ProcessorResult.builder()
                .success(true)
                .orderId(command.getOrderId())
                .resultId(marketOrderId)
                .orderVersion(context.<AppendedEvent>get(RecordPlacementTask.CLIENT_EVENT)
                        .map(AppendedEvent::orderVersion).orElse(null))
                .order(context.<Order>get(PlaceOrderTask.CLIENT).orElse(null))
                .build();
    }

    /** The OrderPlacementPipeline, in the order its tasks run. The only place that order is declared. */
    public TaskPipeline<OrderTaskContext> pipeline() {
        return TaskPipeline.of("OrderPlacementPipeline",
                placeOrderTask,
                deduplicateCommandTask,
                checkExpectedOrderVersionTask,
                validatePlacementTask,
                buildMarketOrderTask,
                setOrderStateTask,
                persistOrderTask,
                publishOrderEventTask,
                recordPlacementTask);
    }
}
