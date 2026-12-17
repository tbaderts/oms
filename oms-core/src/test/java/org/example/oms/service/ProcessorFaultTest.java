package org.example.oms.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.common.model.cmd.ExecutionBustCmd;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.OrderCancelCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskOrchestrator;
import org.example.common.orchestration.TaskResult;
import org.example.oms.mapper.OrderMapper;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.command.OrderCreateCommandProcessor;
import org.example.oms.service.command.tasks.PersistOrderTask;
import org.example.oms.service.command.tasks.PublishOrderEventTask;
import org.example.oms.service.execution.ExecutionCommandProcessor;
import org.example.oms.service.execution.ExecutionLifecycleCommandProcessor;
import org.example.oms.service.execution.tasks.PersistExecutionTask;
import org.example.oms.service.execution.tasks.RecordExecutionLifecycleTask;
import org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor;
import org.example.oms.service.place.OrderPlaceCommandProcessor;
import org.example.oms.service.tree.TreeLock;
import org.example.oms.testsupport.MockedProcessors;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * SPEC-0134: what each of the five command processors does with a failed pipeline. A task that
 * fails with an exception is a fault and is thrown on; a task that refuses with a message, or with
 * a duplicate command, gives an unsuccessful result as before.
 *
 * <p>Each processor is built with a mock for every task and a real orchestrator, so the test sees
 * the processor's own handling and nothing of a task's.
 */
class ProcessorFaultTest {

    private static final String ORDER_ID = "ORD-1";

    /** A processor ready to run, the task this test makes fail, and the call that runs it. */
    record Scenario(MockedProcessors.Built<?> built, Task<?> task, Supplier<ProcessorResult> process) {

        @SuppressWarnings({"unchecked", "rawtypes"})
        void taskFailsWith(RuntimeException failure) throws Exception {
            // doThrow, not when(…): calling the stubbed execute would run its answer and move the stubbing to getName.
            doThrow(failure).when((Task) task).execute(any());
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        void taskReturns(TaskResult result) throws Exception {
            doReturn(result).when((Task) task).execute(any());
        }
    }

    static Stream<Named<Supplier<Scenario>>> processors() {
        return Stream.of(
                Named.of("OrderCreateCommandProcessor", ProcessorFaultTest::create),
                Named.of("OrderPlaceCommandProcessor", ProcessorFaultTest::place),
                Named.of("OrderLifecycleCommandProcessor", ProcessorFaultTest::lifecycle),
                Named.of("ExecutionCommandProcessor", ProcessorFaultTest::execution),
                Named.of("ExecutionLifecycleCommandProcessor", ProcessorFaultTest::executionLifecycle));
    }

    // AC-2
    @ParameterizedTest
    @MethodSource("processors")
    void taskFaultIsThrown(Supplier<Scenario> processor) throws Exception {
        Scenario scenario = processor.get();
        QueryTimeoutException timeout = new QueryTimeoutException("statement cancelled");
        scenario.taskFailsWith(timeout);

        PipelineFaultException fault = assertThrows(PipelineFaultException.class, () -> scenario.process().get());

        assertSame(timeout, fault.getCause(), "the task's exception is the cause, for the error policy to classify");
        assertEquals(scenario.task().getName(), fault.getTaskName());
    }

    // AC-3
    @Test
    void createRethrowsAConcurrencyFailure() throws Exception {
        Scenario scenario = create();
        CannotAcquireLockException deadlock = new CannotAcquireLockException("deadlock detected");
        scenario.taskFailsWith(deadlock);

        assertSame(deadlock, assertThrows(CannotAcquireLockException.class, () -> scenario.process().get()));
    }

    // AC-7
    @ParameterizedTest
    @MethodSource("processors")
    void refusalIsReturnedNotThrown(Supplier<Scenario> processor) throws Exception {
        Scenario scenario = processor.get();
        scenario.taskReturns(TaskResult.failed(scenario.task().getName(), "the business rule it broke"));

        ProcessorResult result = scenario.process().get();

        assertFalse(result.isSuccess());
        assertFalse(result.isDuplicate());
        assertEquals("the business rule it broke", result.getErrorMessage());
    }

    // AC-7: the unique (order_id, command_id) caught a race the lookup could not see (SPEC-0046).
    @ParameterizedTest
    @MethodSource("processors")
    void duplicateFromTheConstraintIsARefusal(Supplier<Scenario> processor) throws Exception {
        Scenario scenario = processor.get();
        scenario.taskFailsWith(new DuplicateCommandException(ORDER_ID, "C-1"));

        ProcessorResult result = scenario.process().get();

        assertFalse(result.isSuccess());
        assertTrue(result.isDuplicate());
        assertEquals("Duplicate command C-1 for order " + ORDER_ID, result.getErrorMessage());
    }

    // AC-9: one failure, one ERROR line, from the orchestrator, with the stack trace.
    @ParameterizedTest
    @MethodSource("processors")
    void oneErrorEventPerFault(Supplier<Scenario> processor) throws Exception {
        Scenario scenario = processor.get();
        QueryTimeoutException timeout = new QueryTimeoutException("statement cancelled");
        scenario.taskFailsWith(timeout);

        List<ILoggingEvent> errors = errorsLoggedBy(
                () -> assertThrows(PipelineFaultException.class, () -> scenario.process().get()));

        assertEquals(1, errors.size(), () -> "one ERROR event: " + errors);
        ILoggingEvent error = errors.getFirst();
        assertEquals(TaskOrchestrator.class.getName(), error.getLoggerName());
        assertEquals(QueryTimeoutException.class.getName(), error.getThrowableProxy().getClassName(),
                "the stack trace is attached");
    }

    // AC-9: a refusal is not an error.
    @ParameterizedTest
    @MethodSource("processors")
    void refusalWritesNoErrorEvent(Supplier<Scenario> processor) throws Exception {
        Scenario scenario = processor.get();
        scenario.taskReturns(TaskResult.failed(scenario.task().getName(), "the business rule it broke"));

        List<ILoggingEvent> errors = errorsLoggedBy(() -> scenario.process().get());

        assertTrue(errors.isEmpty(), () -> "no ERROR event for a refusal: " + errors);
    }

    /** The ERROR events any class under {@code org.example} logs while {@code action} runs. */
    private static List<ILoggingEvent> errorsLoggedBy(Runnable action) {
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        Logger logger = (Logger) LoggerFactory.getLogger("org.example");
        logger.addAppender(logs);
        try {
            action.run();
        } finally {
            logger.detachAppender(logs);
        }
        return logs.list.stream().filter(event -> event.getLevel().isGreaterOrEqual(Level.ERROR)).toList();
    }

    // AC-8: an insert that fails on anything but the unique (session_id, cl_ord_id) is a fault, not a duplicate.
    @Test
    void createWithAnotherIntegrityViolationIsAFault() {
        OrderRepository orders = mock(OrderRepository.class);
        DataIntegrityViolationException violation = new DataIntegrityViolationException(
                "could not execute statement",
                new org.hibernate.exception.ConstraintViolationException(
                        "violates check constraint", new java.sql.SQLException("violates check constraint", "23514"),
                        "orders_order_qty_check"));
        when(orders.saveAndFlush(any())).thenThrow(violation);
        var built = MockedProcessors.build(
                OrderCreateCommandProcessor.class, new TaskOrchestrator(), new PersistOrderTask(orders));
        when(built.dependency(OrderMapper.class).toOrder(any()))
                .thenReturn(Order.builder().sessionId("SES-1").clOrdId("CL-1").build());
        OrderCreateCmd command =
                new OrderCreateCmd(new org.example.common.model.cmd.Order().clOrdId("CL-1"), "OrderCreateCmd");

        PipelineFaultException fault = assertThrows(
                PipelineFaultException.class, () -> built.processor().process(command, Instant.now()));

        assertSame(violation, fault.getCause());
        assertEquals("PersistOrderTask", fault.getTaskName());
    }

    // --- the five processors ---------------------------------------------------------------------

    private static Scenario create() {
        var built = MockedProcessors.build(OrderCreateCommandProcessor.class, new TaskOrchestrator());
        when(built.dependency(OrderMapper.class).toOrder(any())).thenReturn(Order.builder().clOrdId("CL-1").build());
        OrderCreateCmd command =
                new OrderCreateCmd(new org.example.common.model.cmd.Order().clOrdId("CL-1"), "OrderCreateCmd");
        return new Scenario(built, built.dependency(PublishOrderEventTask.class),
                () -> built.processor().process(command, Instant.now()));
    }

    private static Scenario place() {
        var built = MockedProcessors.build(OrderPlaceCommandProcessor.class, new TaskOrchestrator());
        OrderPlaceCmd command = new OrderPlaceCmd(ORDER_ID, new BigDecimal("10"), "OrderPlaceCmd");
        return new Scenario(built, built.dependency(PublishOrderEventTask.class),
                () -> built.processor().process(command, Instant.now()));
    }

    private static Scenario lifecycle() {
        var built = MockedProcessors.build(OrderLifecycleCommandProcessor.class, new TaskOrchestrator());
        OrderCancelCmd command = new OrderCancelCmd(ORDER_ID, "OrderCancelCmd");
        return new Scenario(built, built.dependency(PublishOrderEventTask.class),
                () -> built.processor().process(command, Instant.now()));
    }

    private static Scenario execution() {
        var built = MockedProcessors.build(ExecutionCommandProcessor.class, new TaskOrchestrator());
        lockedOrder(built);
        Execution fill = Execution.builder()
                .orderId(ORDER_ID).execId("E-1").lastQty(new BigDecimal("10")).lastPx(new BigDecimal("170")).build();
        ExecutionCreateCmd command = new ExecutionCreateCmd().type("ExecutionCreateCmd");
        return new Scenario(built, built.dependency(PersistExecutionTask.class),
                () -> built.processor().process(fill, command));
    }

    private static Scenario executionLifecycle() {
        var built = MockedProcessors.build(ExecutionLifecycleCommandProcessor.class, new TaskOrchestrator());
        lockedOrder(built);
        ExecutionBustCmd command = new ExecutionBustCmd(ORDER_ID, "E-1", "ExecutionBustCmd");
        return new Scenario(built, built.dependency(RecordExecutionLifecycleTask.class),
                () -> built.processor().process(command, Instant.now()));
    }

    /** The fill and execution lifecycle processors lock the order before their pipeline runs. */
    private static void lockedOrder(MockedProcessors.Built<?> built) {
        Order order = Order.builder().orderId(ORDER_ID).build();
        when(built.dependency(TreeLock.class).lock(ORDER_ID)).thenReturn(Optional.of(new TreeLock.Locked(order, null)));
    }
}
