package org.omslab.core.service.command.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.OrderCancelRequestCmd;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.OrderEventAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PublishOrderEventTaskTest {

    @Mock private OrderEventAppender orderEventAppender;

    @InjectMocks private PublishOrderEventTask task;

    @Test
    void execute_recordsNewOrderEventThroughTheSharedAppender() throws Exception {
        Order order = Order.builder().id(100L).orderId("ORD-100").build();
        OrderTaskContext context = new OrderTaskContext(order);
        OrderCreateCmd command = new OrderCreateCmd().type("OrderCreateCmd");
        context.setCommand(command);

        when(orderEventAppender.appendOrderEvent(order, Event.NEW_ORDER, command)).thenReturn(new AppendedEvent(901L, 1L));

        TaskResult result = task.execute(context);

        verify(orderEventAppender).appendOrderEvent(order, Event.NEW_ORDER, command);
        assertEquals(TaskResult.Status.SUCCESS, result.getStatus());
        assertEquals(new AppendedEvent(901L, 1L), context.get(AppendedEvent.KEY).orElseThrow());
    }

    @Test
    void execute_recordsTheEventChosenByThePipeline() throws Exception {
        Order order = Order.builder().id(102L).orderId("ORD-102").build();
        OrderTaskContext context = new OrderTaskContext(order);
        OrderCancelRequestCmd command = new OrderCancelRequestCmd().orderId("ORD-102");
        context.setCommand(command);
        context.setEvent(Event.CXL_REQUEST);

        when(orderEventAppender.appendOrderEvent(order, Event.CXL_REQUEST, command)).thenReturn(new AppendedEvent(904L, 4L));

        TaskResult result = task.execute(context);

        verify(orderEventAppender).appendOrderEvent(order, Event.CXL_REQUEST, command);
        assertEquals(TaskResult.Status.SUCCESS, result.getStatus());
        assertEquals(new AppendedEvent(904L, 4L), context.get(AppendedEvent.KEY).orElseThrow());
    }

    // SPEC-0134: the failure leaves the task as itself; the processor throws it on and the command rolls back.
    @Test
    void execute_letsAnAppenderFailureThroughAsItself() {
        Order order = Order.builder().id(101L).orderId("ORD-101").build();
        OrderTaskContext context = new OrderTaskContext(order);
        IllegalStateException failure = new IllegalStateException("outbox unavailable");

        when(orderEventAppender.appendOrderEvent(eq(order), eq(Event.NEW_ORDER), any())).thenThrow(failure);

        org.junit.jupiter.api.Assertions.assertSame(
                failure,
                org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> task.execute(context)));
    }
}
