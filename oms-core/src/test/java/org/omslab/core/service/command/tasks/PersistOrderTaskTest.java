package org.omslab.core.service.command.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;

import org.omslab.common.model.Order;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.command.UsedOrderIds;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

@ExtendWith(MockitoExtension.class)
class PersistOrderTaskTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private UsedOrderIds usedOrderIds;

    @InjectMocks
    private PersistOrderTask task;

    @Test
    void execute_whenDuplicateSessionAndClOrdId_returnsFailure() throws Exception {
        Order order = Order.builder().sessionId("SESSION-1").clOrdId("CL-1").build();
        OrderTaskContext context = new OrderTaskContext(order);

        when(orderRepository.existsBySessionIdAndClOrdId("SESSION-1", "CL-1")).thenReturn(true);

        TaskResult result = task.execute(context);

        assertEquals(TaskResult.Status.FAILED, result.getStatus());
        assertEquals("Duplicate order for sessionId=SESSION-1 and clOrdId=CL-1", result.getMessage());
        verify(orderRepository, never()).saveAndFlush(order);
    }

    @Test
    void execute_whenNoDuplicate_persistsOrder() throws Exception {
        Order order = Order.builder().sessionId("SESSION-2").clOrdId("CL-2").orderId("ORD-2").build();
        Order saved = order.toBuilder().id(100L).build();
        OrderTaskContext context = new OrderTaskContext(order);

        when(orderRepository.existsBySessionIdAndClOrdId("SESSION-2", "CL-2")).thenReturn(false);
        when(orderRepository.saveAndFlush(order)).thenReturn(saved);

        TaskResult result = task.execute(context);

        assertEquals(TaskResult.Status.SUCCESS, result.getStatus());
        assertEquals(saved, context.getOrder());
        verify(orderRepository).saveAndFlush(order);
    }

    // SPEC-0134 AC-8: the unique (session_id, cl_ord_id) is what makes a create a duplicate.
    @Test
    void uniqueSessionClOrdIdViolation_isRefusedAsDuplicate() throws Exception {
        Order order = Order.builder().sessionId("SESSION-3").clOrdId("CL-3").build();
        OrderTaskContext context = new OrderTaskContext(order);
        when(orderRepository.existsBySessionIdAndClOrdId("SESSION-3", "CL-3")).thenReturn(false);
        when(orderRepository.saveAndFlush(order)).thenThrow(violation("uq_orders_session_cl_ord_id"));

        TaskResult result = task.execute(context);

        assertEquals(TaskResult.Status.FAILED, result.getStatus());
        assertEquals("Duplicate order for sessionId=SESSION-3 and clOrdId=CL-3", result.getMessage());
        assertTrue(result.getException().isEmpty(), "a refusal carries no exception");
        assertFalse(context.isValid());
    }

    // SPEC-0134 AC-8: any other integrity violation is a fault of the insert, not a duplicate.
    @Test
    void otherIntegrityViolation_isThrown() {
        Order order = Order.builder().sessionId("SESSION-4").clOrdId("CL-4").build();
        OrderTaskContext context = new OrderTaskContext(order);
        DataIntegrityViolationException other = violation("orders_order_qty_check");
        when(orderRepository.existsBySessionIdAndClOrdId("SESSION-4", "CL-4")).thenReturn(false);
        when(orderRepository.saveAndFlush(order)).thenThrow(other);

        assertSame(other, assertThrows(DataIntegrityViolationException.class, () -> task.execute(context)));
        assertTrue(context.isValid(), "not reported as a validation failure");
    }

    // SPEC-0204 AC-4: an archived order is not in orders any more, so the lookup alone finds its id.
    @Test
    void usedOrderId_isRefusedBeforeTheInsert() throws Exception {
        Order order = Order.builder().sessionId("SESSION-5").clOrdId("CL-5").orderId("ORD-5").build();
        OrderTaskContext context = new OrderTaskContext(order);
        when(usedOrderIds.isUsed("ORD-5")).thenReturn(true);

        assertUsedOrderIdRefused(task.execute(context), context);
        verify(orderRepository, never()).saveAndFlush(order);
    }

    // SPEC-0204 AC-5: a concurrent create with the same orderId, which the lookup cannot see.
    @Test
    void orderIdConstraintViolationIsRefused() throws Exception {
        Order order = Order.builder().sessionId("SESSION-5").clOrdId("CL-5").orderId("ORD-5").build();
        OrderTaskContext context = new OrderTaskContext(order);
        when(orderRepository.saveAndFlush(order)).thenThrow(violation("uq_orders_order_id"));

        assertUsedOrderIdRefused(task.execute(context), context);
    }

    private static void assertUsedOrderIdRefused(TaskResult result, OrderTaskContext context) {
        assertEquals(TaskResult.Status.FAILED, result.getStatus());
        assertEquals("orderId ORD-5 is already used by another order", result.getMessage());
        assertTrue(result.getException().isEmpty(), "a refusal carries no exception");
        assertFalse(context.isValid());
    }

    // SPEC-0204 AC-6: an id that the OMS generated is new, so a normal create pays for no lookup.
    @Test
    void generatedIdIsNotLookedUp() throws Exception {
        Order order = Order.builder().sessionId("SESSION-6").clOrdId("CL-6").orderId("ORD-6").build();
        OrderTaskContext context = new OrderTaskContext(order);
        context.setGeneratedOrderId("ORD-6");
        when(orderRepository.saveAndFlush(order)).thenReturn(order);

        assertEquals(TaskResult.Status.SUCCESS, task.execute(context).getStatus());
        verifyNoInteractions(usedOrderIds);
    }

    private static DataIntegrityViolationException violation(String constraint) {
        return new DataIntegrityViolationException(
                "could not execute statement",
                new ConstraintViolationException(
                        "violates constraint \"" + constraint + "\"",
                        new SQLException("violates constraint \"" + constraint + "\"", "23505"),
                        constraint));
    }
}
