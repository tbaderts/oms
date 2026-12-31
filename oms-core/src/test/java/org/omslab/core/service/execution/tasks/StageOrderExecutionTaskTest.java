package org.omslab.core.service.execution.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.model.msg.OrderExecution;
import org.omslab.common.orchestration.TaskExecutionException;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.mapper.OrderExecutionMessageMapper;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.OrderEventAppender;
import org.omslab.core.service.StagedMessage;

/** SPEC-0191: a fill, bust or correction stages one OrderExecution, and a failure fails the task. */
class StageOrderExecutionTaskTest {

    private final OrderEventAppender appender = mock(OrderEventAppender.class);
    private final StageOrderExecutionTask task =
            new StageOrderExecutionTask(new OrderExecutionMessageMapper(), appender, "the-topic");

    @Test
    void stagesTheFillWithItsOrderUnderTheRootOrdersKey() throws Exception {
        assertTrue(task.execute(context(new AppendedEvent(907L, 7L))).isSuccess());

        ArgumentCaptor<StagedMessage> staged = ArgumentCaptor.forClass(StagedMessage.class);
        verify(appender).stageMessage(staged.capture());
        StagedMessage message = staged.getValue();
        assertEquals("the-topic", message.topic());
        assertEquals("ROOT-1", message.messageKey(), "the order's partition key");
        assertEquals("ORD-1", message.orderId());
        assertEquals(907L, message.eventId(), "the event that caused it");
        assertEquals(7L, message.orderVersion());
        OrderExecution record = (OrderExecution) message.payload();
        assertEquals("EX-1", record.getExecId());
        assertEquals("ORD-1", record.getOrderId());
        assertEquals("ACC-1", record.getAccount(), "the order's values");
        assertEquals(0, BigDecimal.TEN.compareTo(record.getLastQty()), "the fill's values");
        assertEquals(7L, record.getOrderVersion());
        assertEquals(907L, record.getEventId());
    }

    @Test
    void withoutAnAppendedEventTheTaskFails() {
        TaskExecutionException e = assertThrows(TaskExecutionException.class, () -> task.execute(context(null)));

        assertTrue(e.getMessage().contains("ORD-1"), e.getMessage());
        verify(appender, never()).stageMessage(any());
    }

    /** Staging encodes the message, so it can fail on a value the schema cannot carry (SPEC-0134: as itself). */
    @Test
    void aFailureWhileStagingIsThrownOn() {
        IllegalStateException failure = new IllegalStateException("cannot encode");
        doThrow(failure).when(appender).stageMessage(any());

        assertSame(failure, assertThrows(IllegalStateException.class, () -> task.execute(context(new AppendedEvent(907L, 7L)))));
    }

    private static OrderTaskContext context(AppendedEvent event) {
        OrderTaskContext context = new OrderTaskContext(
                Order.builder().orderId("ORD-1").rootOrderId("ROOT-1").account("ACC-1").build());
        context.setExecution(Execution.builder().orderId("ORD-1").execId("EX-1")
                .lastQty(BigDecimal.TEN).lastPx(new BigDecimal("170")).build());
        if (event != null) {
            context.put(AppendedEvent.KEY, event);
        }
        return context;
    }
}
