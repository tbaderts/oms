package org.omslab.core.service.place.tasks;

import java.math.BigDecimal;
import java.time.Instant;

import org.omslab.common.model.Order;
import org.omslab.common.orchestration.Task;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.Cause;
import org.omslab.core.service.OrderEventAppender;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Records the placement on the client order (SPEC-0022), in the market order's transaction: its
 * placeQty grows by the market order's orderQty, and its PLACE event names the market order's
 * NEW_ORDER. The PLACE event carries the command's id under the client order's (order_id, command_id)
 * key, so a redelivered placement fails here as a duplicate and rolls back, market order included.
 */
@Component
@RequiredArgsConstructor
public class RecordPlacementTask implements Task<OrderTaskContext> {

    /** Context key carrying the {@link AppendedEvent} of the client order's PLACE. */
    public static final String CLIENT_EVENT = "clientEvent";

    private final OrderRepository orders;
    private final OrderEventAppender appender;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Order market = context.getOrder();
        AppendedEvent placedEvent = context.<AppendedEvent>get(AppendedEvent.KEY).orElseThrow();
        Order client = context.<Order>get(PlaceOrderTask.CLIENT).orElseThrow();

        BigDecimal placed = client.getPlaceQty() != null ? client.getPlaceQty() : BigDecimal.ZERO;
        Order updated = client.toBuilder()
                .placeQty(placed.add(market.getOrderQty()))
                .transactTime(Instant.now())
                .build();
        Order saved = orders.saveAndFlush(updated);
        AppendedEvent clientEvent = appender.appendOrderEvent(
                saved, Event.PLACE, context.getCommand(), new Cause(market.getOrderId(), placedEvent.orderVersion()));

        context.put(PlaceOrderTask.CLIENT, saved);
        context.put(CLIENT_EVENT, clientEvent);
        return TaskResult.success(getName(), "Client order " + client.getOrderId() + " placed " + market.getOrderQty());
    }
}
