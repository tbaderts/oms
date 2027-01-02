package org.omslab.core.service;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;

import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.orchestration.Task;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.mapper.OrderExecutionMessageMapper;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.command.tasks.PersistOrderTask;
import org.omslab.core.service.command.tasks.PublishOrderEventTask;
import org.omslab.core.service.execution.tasks.PersistExecutionTask;
import org.omslab.core.service.execution.tasks.PublishExecutionEventTask;
import org.omslab.core.service.execution.tasks.StageOrderExecutionTask;
import org.omslab.core.service.execution.tasks.UpdateOrderTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.QueryTimeoutException;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * SPEC-0134 AC-9: a task does not catch, log and wrap what its dependencies throw. The exception
 * leaves the task as itself, and the task writes no ERROR line: the processor throws it on as a
 * fault, and the dispatcher logs it once (SPEC-0141).
 */
class TaskFaultPropagationTest {

    private static final String ORDER_ID = "ORD-1";

    private final QueryTimeoutException timeout = new QueryTimeoutException("statement cancelled");
    private final OrderRepository orders = mock(OrderRepository.class);
    private final ExecutionRepository executions = mock(ExecutionRepository.class);
    private final OrderEventAppender appender = mock(OrderEventAppender.class);

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger serviceLogger = (Logger) LoggerFactory.getLogger("org.omslab.core.service");

    @BeforeEach
    void captureLogs() {
        logs.start();
        serviceLogger.addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        serviceLogger.detachAppender(logs);
    }

    @Test
    void persistOrderTask() {
        when(orders.saveAndFlush(any())).thenThrow(timeout);

        assertThrownAsItself(new PersistOrderTask(orders, mock(org.omslab.core.service.command.UsedOrderIds.class)), orderContext());
    }

    @Test
    void publishOrderEventTask() {
        when(appender.appendOrderEvent(any(), any(), any())).thenThrow(timeout);

        assertThrownAsItself(new PublishOrderEventTask(appender), orderContext());
    }

    @Test
    void persistExecutionTask() {
        when(executions.save(any())).thenThrow(timeout);

        assertThrownAsItself(new PersistExecutionTask(executions), fillContext());
    }

    @Test
    void updateOrderTask() {
        when(orders.save(any())).thenThrow(timeout);

        assertThrownAsItself(new UpdateOrderTask(orders), fillContext());
    }

    @Test
    void publishExecutionEventTask() {
        when(appender.appendExecutionEvent(any(), any(), any(), any())).thenThrow(timeout);

        assertThrownAsItself(new PublishExecutionEventTask(appender), fillContext());
    }

    @Test
    void stageOrderExecutionTask() {
        OrderExecutionMessageMapper mapper = mock(OrderExecutionMessageMapper.class);
        when(mapper.toOrderExecutionMessage(any(), any(), any(), any())).thenThrow(timeout);

        assertThrownAsItself(new StageOrderExecutionTask(mapper, appender, "oms_order_executions"), fillContext());
    }

    private void assertThrownAsItself(Task<OrderTaskContext> task, OrderTaskContext context) {
        assertSame(timeout, assertThrows(QueryTimeoutException.class, () -> task.execute(context)),
                task.getName() + " lets the exception through as itself");
        assertTrue(logs.list.stream().noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.ERROR)),
                () -> task.getName() + " logs no ERROR line of its own: " + logs.list);
    }

    private static OrderTaskContext orderContext() {
        return new OrderTaskContext(
                Order.builder().orderId(ORDER_ID).sessionId("SES-1").clOrdId("CL-1").state(State.NEW).build());
    }

    private static OrderTaskContext fillContext() {
        Order order = Order.builder()
                .orderId(ORDER_ID)
                .state(State.LIVE)
                .orderQty(new BigDecimal("100"))
                .cumQty(BigDecimal.ZERO)
                .leavesQty(new BigDecimal("100"))
                .build();
        OrderTaskContext context = new OrderTaskContext(order);
        context.setExecution(Execution.builder()
                .orderId(ORDER_ID).execId("E-1").lastQty(new BigDecimal("10")).lastPx(new BigDecimal("170")).build());
        context.setCalculatedCumQty(new BigDecimal("10"));
        context.setCalculatedLeavesQty(new BigDecimal("90"));
        context.setNewOrderState(State.LIVE);
        context.put(AppendedEvent.KEY, new AppendedEvent(903L, 3L));
        return context;
    }
}
