package org.example.oms.service.command.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;

import org.example.common.model.Order;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.OrderRepository;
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

    private static DataIntegrityViolationException violation(String constraint) {
        return new DataIntegrityViolationException(
                "could not execute statement",
                new ConstraintViolationException(
                        "violates constraint \"" + constraint + "\"",
                        new SQLException("violates constraint \"" + constraint + "\"", "23505"),
                        constraint));
    }
}
