package org.example.oms.service.command.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.example.common.model.Order;
import org.example.common.util.OrderIds;
import org.example.oms.model.OrderTaskContext;
import org.junit.jupiter.api.Test;

/** SPEC-0087: the OMS assigns a ULID order id, and keeps one the create already carries. */
class AssignOrderIdTaskTest {

    private final AssignOrderIdTask task = new AssignOrderIdTask();

    /** AC-1. */
    @Test
    void assignsUlidWhenMissing() {
        OrderTaskContext context = new OrderTaskContext(Order.builder().symbol("AAPL").build());
        assertTrue(task.getPrecondition().test(context));

        assertTrue(task.execute(context).isSuccess());

        String orderId = context.getOrder().getOrderId();
        assertTrue(OrderIds.ULID.matcher(orderId).matches(), orderId);
        assertFalse(orderId.startsWith("ORD-"));
        assertEquals(orderId, context.getGeneratedOrderId());
    }

    /** AC-7. */
    @Test
    void skipsWhenOrderIdPresent() {
        OrderTaskContext context = new OrderTaskContext(Order.builder().orderId("ORD-legacy-1").build());

        assertFalse(task.getPrecondition().test(context));
        assertEquals("ORD-legacy-1", context.getOrder().getOrderId());
    }
}
