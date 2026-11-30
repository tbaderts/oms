package org.example.oms.service.place;

import java.time.Instant;

import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.orchestration.TaskOrchestrator.PipelineResult;
import org.example.common.orchestration.TaskOrchestrator;
import org.example.common.orchestration.TaskPipeline;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.PipelineResults;
import org.example.oms.service.command.tasks.CheckExpectedVersionTask;
import org.example.oms.service.command.tasks.PersistOrderTask;
import org.example.oms.service.command.tasks.PublishOrderEventTask;
import org.example.oms.service.command.tasks.SetOrderStateTask;
import org.example.oms.service.place.tasks.BuildMarketOrderTask;
import org.example.oms.service.place.tasks.PlaceOrderTask;
import org.example.oms.service.place.tasks.RecordPlacementTask;
import org.example.oms.service.place.tasks.ValidatePlacementTask;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import io.micrometer.observation.annotation.Observed;
import lombok.Builder;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Places a market order for part of a client order (OrderPlaceCmd, SPEC-0022), in one transaction:
 *
 * <ol>
 *   <li>{@link PlaceOrderTask}: lock the client order, root first;
 *   <li>{@code DeduplicateCommandTask}: a redelivered placement is a duplicate (409), even after the
 *       first one used up the unplaced quantity (design D15);
 *   <li>{@link CheckExpectedVersionTask}: the client's version, when the command names one;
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
    private final org.example.oms.service.lifecycle.tasks.DeduplicateCommandTask deduplicateCommandTask;
    private final CheckExpectedVersionTask checkExpectedVersionTask;
    private final ValidatePlacementTask validatePlacementTask;
    private final BuildMarketOrderTask buildMarketOrderTask;
    private final SetOrderStateTask setOrderStateTask;
    private final PersistOrderTask persistOrderTask;
    private final PublishOrderEventTask publishOrderEventTask;
    private final RecordPlacementTask recordPlacementTask;

    @Transactional
    @Observed(name = "oms.order-place-processor.process")
    public OrderPlaceResult process(OrderPlaceCmd command, Instant receivedTime) {
        log.info("Processing OrderPlaceCmd: {} of client order {}", command.getOrderQty(), command.getOrderId());

        OrderTaskContext context = new OrderTaskContext();
        context.setCommand(command);
        context.setReceivedTime(receivedTime);
        PipelineResult result = orchestrator.execute(buildPipeline(), context);

        if (!result.isSuccess()) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            PipelineResults.rethrowConcurrencyFailure(result);
            String reason = PipelineResults.refusalReason(result, context, "Placement failed");
            log.warn("OrderPlaceCmd refused for client order {}: {}", command.getOrderId(), reason);
            return OrderPlaceResult.builder()
                    .success(false)
                    .duplicate(PipelineResults.isDuplicate(result, context))
                    .notFound(context.<Boolean>get(PlaceOrderTask.NOT_FOUND).orElse(false))
                    .clientOrderId(command.getOrderId())
                    .errorMessage(reason)
                    .build();
        }

        String marketOrderId = context.getOrder().getOrderId();
        log.info("Placed market order {} for {} of client order {}", marketOrderId, command.getOrderQty(), command.getOrderId());
        return OrderPlaceResult.builder()
                .success(true)
                .clientOrderId(command.getOrderId())
                .marketOrderId(marketOrderId)
                .eventVersion(context.<Long>get(RecordPlacementTask.CLIENT_EVENT_VERSION).orElse(null))
                .build();
    }

    private TaskPipeline<OrderTaskContext> buildPipeline() {
        return TaskPipeline.<OrderTaskContext>builder("OrderPlacementPipeline")
                .addTask(placeOrderTask)
                .addTask(deduplicateCommandTask)
                .addTask(checkExpectedVersionTask)
                .addTask(validatePlacementTask)
                .addTask(buildMarketOrderTask)
                .addTask(setOrderStateTask)
                .addTask(persistOrderTask)
                .addTask(publishOrderEventTask)
                .addTask(recordPlacementTask)
                .sortByOrder(true)
                .stopOnFailure(true)
                .build();
    }

    @Builder
    @Getter
    public static class OrderPlaceResult {
        private final boolean success;
        /** Refused because the client order already recorded this commandId. */
        private final boolean duplicate;
        /** Refused because the client order does not exist. */
        private final boolean notFound;
        private final String clientOrderId;
        /** The market order created, when applied. */
        private final String marketOrderId;
        /** The version of the client order's PLACE event, when applied. */
        private final Long eventVersion;
        private final String errorMessage;
    }
}
