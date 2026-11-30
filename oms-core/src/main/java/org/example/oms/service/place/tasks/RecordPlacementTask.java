package org.example.oms.service.place.tasks;

import java.math.BigDecimal;
import java.time.Instant;

import org.example.common.model.Order;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.Event;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.Cause;
import org.example.oms.service.OrderEventAppender;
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

    /** Context key carrying the version of the client order's PLACE event. */
    public static final String CLIENT_EVENT_VERSION = "clientEventVersion";

    private final OrderRepository orders;
    private final OrderEventAppender appender;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Order market = context.getOrder();
        long marketVersion = context.<Long>get("eventVersion").orElseThrow();
        Order client = context.<Order>get(PlaceOrderTask.CLIENT).orElseThrow();

        BigDecimal placed = client.getPlaceQty() != null ? client.getPlaceQty() : BigDecimal.ZERO;
        Order updated = client.toBuilder()
                .placeQty(placed.add(market.getOrderQty()))
                .transactTime(Instant.now())
                .build();
        Order saved = orders.saveAndFlush(updated);
        long version = appender.appendOrderEvent(
                saved, Event.PLACE, context.getCommand(), new Cause(market.getOrderId(), marketVersion));

        context.put(PlaceOrderTask.CLIENT, saved);
        context.put(CLIENT_EVENT_VERSION, version);
        return TaskResult.success(getName(), "Client order " + client.getOrderId() + " placed " + market.getOrderQty());
    }

    @Override
    public int getOrder() {
        return 600;
    }
}
