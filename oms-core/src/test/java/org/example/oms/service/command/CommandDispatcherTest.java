package org.example.oms.service.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.OrderCloseCmd;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCancelRequestCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.oms.service.ProcessorResult;
import org.example.oms.mapper.OrderMapper;
import org.example.oms.model.CommandSource;
import org.example.oms.service.commandlog.CommandLogWriter;
import org.example.oms.service.execution.ExecutionCommandProcessor;
import org.example.oms.service.execution.ExecutionLifecycleCommandProcessor;
import org.example.oms.service.lifecycle.LifecycleAction;
import org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor;
import org.example.oms.service.place.OrderPlaceCommandProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;

/**
 * SPEC-0046: one place routes every command and logs what became of it. Applied commands are
 * logged in the command's transaction, refused and failed ones on their own.
 */
@ExtendWith(MockitoExtension.class)
class CommandDispatcherTest {

    private static final Instant RECEIVED = Instant.parse("2026-11-07T10:00:00Z");
    private static final CommandOrigin REST = CommandOrigin.rest(null, RECEIVED);

    @Mock private OrderCreateCommandProcessor create;
    @Mock private ExecutionCommandProcessor execution;
    @Mock private OrderLifecycleCommandProcessor lifecycle;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderPlaceCommandProcessor place;
    @Mock private ExecutionLifecycleCommandProcessor executionLifecycle;
    @Mock private CommandLogWriter log;
    @Mock private jakarta.persistence.EntityManager entityManager;

    private CommandDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        dispatcher = new CommandDispatcher(new CommandRegistry(CommandRegistrations.types(
                create, execution, place, lifecycle, executionLifecycle, orderMapper)), log, entityManager);
    }

    @Test
    void appliedLifecycleCommandIsLoggedWithItsEventVersion() {
        var command = new OrderCancelRequestCmd("ORD-1", "OrderCancelRequestCmd").commandId("C-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("ORD-1").action(LifecycleAction.CANCEL_REQUEST).eventVersion(3L).build());

        var applied = assertInstanceOf(CommandDispatch.Applied.class, dispatcher.dispatch(command, REST));

        assertEquals("ORD-1", applied.orderId());
        assertEquals(3L, applied.eventVersion());
        assertEquals("CANCEL_REQUEST applied to order ORD-1", applied.message());
        verify(log).applied(command, REST, "ORD-1", 3L);
        verify(log, never()).refused(any(), any(), any(), any());
    }

    @Test
    void acceptKeepsItsMessages() {
        var command = new OrderAcceptCmd("ORD-2", "OrderAcceptCmd");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-2").resultId("ORD-2").action(LifecycleAction.ACCEPT).eventVersion(2L).build());

        var applied = assertInstanceOf(CommandDispatch.Applied.class, dispatcher.dispatch(command, REST));

        assertEquals("Order accepted successfully: ORD-2", applied.message());
    }

    @Test
    void refusedCommandIsLoggedAsRefusedWithItsReason() {
        var command = new OrderCancelRequestCmd("ORD-1", "OrderCancelRequestCmd");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(false).orderId("ORD-1").action(LifecycleAction.CANCEL_REQUEST)
                .errorMessage("CANCEL_REQUEST not allowed").build());

        var refused = assertInstanceOf(CommandDispatch.Refused.class, dispatcher.dispatch(command, REST));

        assertEquals("CANCEL_REQUEST not allowed", refused.reason());
        assertEquals(false, refused.duplicate());
        verify(log).refused(command, REST, "ORD-1", "CANCEL_REQUEST not allowed");
        verify(log, never()).applied(any(), any(), any(), any());
    }

    @Test
    void duplicateIsARefusalMarkedDuplicate() {
        var command = new OrderCancelRequestCmd("ORD-1", "OrderCancelRequestCmd").commandId("C-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(false).duplicate(true).orderId("ORD-1").action(LifecycleAction.CANCEL_REQUEST)
                .errorMessage("Duplicate command C-1 for order ORD-1").build());

        var refused = assertInstanceOf(CommandDispatch.Refused.class, dispatcher.dispatch(command, REST));

        assertTrue(refused.duplicate());
        assertEquals("C-1", refused.commandId());
        verify(log).refused(command, REST, "ORD-1", "Duplicate command C-1 for order ORD-1");
    }

    @Test
    void failureIsLoggedAsFailedAndRethrown() {
        var command = new ExecutionCreateCmd().type("ExecutionCreateCmd")
                .execution(new org.example.common.model.cmd.Execution().execId("EX-1").orderId("ORD-404"));
        Execution mapped = Execution.builder().execId("EX-1").orderId("ORD-404").build();
        when(orderMapper.toExecution(command.getExecution())).thenReturn(mapped);
        IllegalArgumentException missing = new IllegalArgumentException("Order not found for orderId: ORD-404");
        when(execution.process(mapped, command)).thenThrow(missing);
        CommandOrigin kafka = CommandOrigin.kafka("exchange-simulator", RECEIVED);

        assertSame(missing, assertThrows(IllegalArgumentException.class, () -> dispatcher.dispatch(command, kafka)));

        verify(log).failed(command, kafka, "ORD-404", "Order not found for orderId: ORD-404");
        assertEquals(CommandSource.KAFKA, kafka.source());
        assertEquals("exchange-simulator", kafka.principal());
    }

    /** SPEC-0134: the FAILED reason of a pipeline fault names the task and the cause, once. */
    @Test
    void pipelineFaultIsLoggedAsFailedWithItsCauseOnce() {
        var command = new OrderCancelRequestCmd("ORD-1", "OrderCancelRequestCmd");
        var fault = new org.example.oms.service.PipelineFaultException(
                "OrderCancelPipeline", "PublishOrderEventTask", new QueryTimeoutException("statement timeout"));
        when(lifecycle.process(command, RECEIVED)).thenThrow(fault);

        assertSame(fault, assertThrows(RuntimeException.class, () -> dispatcher.dispatch(command, REST)));

        verify(log).failed(command, REST, "ORD-1", "PublishOrderEventTask of OrderCancelPipeline failed: statement timeout");
    }

    /**
     * SPEC-0136: a lock wait that only shows when the command's changes are written (an insert behind
     * a table lock) fails the flush with a JPA exception. It leaves the dispatcher as Spring's
     * concurrency failure, which is what the Kafka back-off and the REST advice recognise.
     */
    @Test
    void lockTimeoutAtTheFlushIsAConcurrencyFailure() {
        var command = new OrderCancelRequestCmd("ORD-1", "OrderCancelRequestCmd");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("ORD-1").action(LifecycleAction.CANCEL_REQUEST).eventVersion(3L).build());
        var lockTimeout = new jakarta.persistence.PessimisticLockException("could not execute batch",
                new org.hibernate.exception.LockTimeoutException("canceling statement due to lock timeout",
                        new java.sql.SQLException("canceling statement due to lock timeout", "55P03"), "insert into t"));
        org.mockito.Mockito.doThrow(lockTimeout).when(entityManager).flush();

        var thrown = assertThrows(org.springframework.dao.ConcurrencyFailureException.class,
                () -> dispatcher.dispatch(command, REST));

        assertEquals("55P03", ((java.sql.SQLException) org.springframework.core.NestedExceptionUtils
                .getMostSpecificCause(thrown)).getSQLState(), "the database's error is kept as the cause");
        verify(log).failed(eq(command), eq(REST), eq("ORD-1"), anyString());
    }

    /** As above for a lost race that only shows at the flush: the row was changed by another transaction. */
    @Test
    void optimisticConflictAtTheFlushIsAConcurrencyFailure() {
        var command = new OrderCancelRequestCmd("ORD-1", "OrderCancelRequestCmd");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("ORD-1").action(LifecycleAction.CANCEL_REQUEST).eventVersion(3L).build());
        org.mockito.Mockito.doThrow(new jakarta.persistence.OptimisticLockException("row was updated by another transaction",
                new org.hibernate.StaleObjectStateException("Order", 1L))).when(entityManager).flush();

        assertThrows(OptimisticLockingFailureException.class, () -> dispatcher.dispatch(command, REST));

        verify(log).failed(eq(command), eq(REST), eq("ORD-1"), anyString());
    }

    /** Only a concurrency failure is translated: any other failure of the flush is rethrown as it is. */
    @Test
    void otherFailureOfTheFlushKeepsItsType() {
        var command = new OrderCancelRequestCmd("ORD-1", "OrderCancelRequestCmd");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("ORD-1").action(LifecycleAction.CANCEL_REQUEST).eventVersion(3L).build());
        var broken = new jakarta.persistence.PersistenceException("could not write");
        org.mockito.Mockito.doThrow(broken).when(entityManager).flush();

        assertSame(broken, assertThrows(RuntimeException.class, () -> dispatcher.dispatch(command, REST)));

        verify(log).failed(eq(command), eq(REST), eq("ORD-1"), anyString());
    }

    @Test
    void concurrencyConflictIsLoggedAsFailedAndRethrown() {
        var command = new OrderCancelRequestCmd("ORD-1", "OrderCancelRequestCmd");
        when(lifecycle.process(command, RECEIVED)).thenThrow(new OptimisticLockingFailureException("order changed"));

        assertThrows(OptimisticLockingFailureException.class, () -> dispatcher.dispatch(command, REST));

        verify(log).failed(eq(command), eq(REST), eq("ORD-1"), anyString());
    }

    @Test
    void appliedFillAndCreateReportTheirIds() {
        var fill = new ExecutionCreateCmd().type("ExecutionCreateCmd")
                .execution(new org.example.common.model.cmd.Execution().execId("EX-1").orderId("ORD-1"));
        Execution mapped = Execution.builder().execId("EX-1").orderId("ORD-1").build();
        when(orderMapper.toExecution(fill.getExecution())).thenReturn(mapped);
        when(execution.process(mapped, fill)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("EX-1").order(Order.builder().orderId("ORD-1").build()).execution(mapped).eventVersion(4L).build());
        var created = new OrderCreateCmd().type("OrderCreateCmd");
        when(create.process(created, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-9").resultId("ORD-9").eventVersion(1L).build());

        var appliedFill = assertInstanceOf(CommandDispatch.Applied.class, dispatcher.dispatch(fill, REST));
        var appliedCreate = assertInstanceOf(CommandDispatch.Applied.class, dispatcher.dispatch(created, REST));

        assertEquals("EX-1", appliedFill.resultId());
        assertTrue(appliedFill.created());
        assertEquals("ORD-9", appliedCreate.resultId());
        assertEquals("Order created successfully: ORD-9", appliedCreate.message());
        verify(log).applied(fill, REST, "ORD-1", 4L);
        verify(log).applied(created, REST, "ORD-9", 1L);
    }

    static Stream<Command> samples() {
        return CommandSamples.all().stream();
    }

    /** SPEC-0106 AC-3: a processor that throws leaves a FAILED row naming the order the command names. */
    @ParameterizedTest
    @MethodSource("samples")
    void failureLogsTheOrderIdOfEveryRegisteredType(Command command) {
        IllegalStateException boom = new IllegalStateException("database down");
        lenient().when(create.process(any(), any())).thenThrow(boom);
        lenient().when(execution.process(any(), any())).thenThrow(boom);
        lenient().when(place.process(any(), any())).thenThrow(boom);
        lenient().when(lifecycle.process(any(), any())).thenThrow(boom);
        lenient().when(executionLifecycle.process(any(), any())).thenThrow(boom);

        assertSame(boom, assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(command, REST)));

        verify(log).failed(command, REST, CommandSamples.orderIdOf(command), "database down");
    }

    /** SPEC-0106 AC-6: a type without a registry entry is unsupported, logged refused, and processed nowhere. */
    @Test
    void unregisteredType_isUnsupportedAndLoggedRefused() {
        List<CommandType<?, ?>> withoutClose = CommandRegistrations.types(create, execution, place, lifecycle, executionLifecycle, orderMapper)
                .stream().filter(type -> type.model() != OrderCloseCmd.class).toList();
        var partial = new CommandDispatcher(new CommandRegistry(withoutClose), log, entityManager);
        var command = new OrderCloseCmd("ORD-1", "OrderCloseCmd");

        var unsupported = assertInstanceOf(CommandDispatch.Unsupported.class, partial.dispatch(command, REST));

        assertEquals("Command type not yet implemented: OrderCloseCmd", unsupported.message());
        // Without an entry nothing knows where the type keeps its order id.
        assertEquals(null, unsupported.orderId());
        verify(log).refused(command, REST, null, "Command type not yet implemented: OrderCloseCmd");
        verifyNoInteractions(create, execution, place, lifecycle, executionLifecycle);
    }
}
