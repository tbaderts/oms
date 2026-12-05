package org.example.oms.model;

import org.example.common.model.Order;
import org.example.oms.service.eventlog.OrderSnapshotCodec;

/** Test helper: the stored snapshot JSON of an order, as the appender writes it (SPEC-0111). */
public final class OrderSnapshots {

    private static final OrderSnapshotCodec CODEC = new OrderSnapshotCodec();

    private OrderSnapshots() {
    }

    /** The JSON the appender would store for this order. */
    public static String json(Order order) {
        return CODEC.encode(order);
    }

    /** An event's stored snapshot, decoded through the production codec. */
    public static Order decode(OrderEvent event) {
        return CODEC.decode(event);
    }
}
