package org.example.oms.service.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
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
import org.example.oms.support.CommandPathLog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;

import ch.qos.logback.classic.Level;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0046: one place routes every command and logs what became of it. Applied commands are
 * logged in the command's transaction, refused and failed ones on their own, after that transaction
 * has ended (SPEC-0137).
 *
 * <p>The transaction manager is a mock: the template asks it for a status, and ends the transaction
 * with {@code commit(status)}, which a real manager turns into a rollback when the status is
 * rollback-only.
 */
@ExtendWith(MockitoExtension.class)
class CommandDispatcherTest {

    private static final Instant RECEIVED = Instant.parse("2026-11-07T10:00:00Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final CommandStringLimits LIMITS =
            new CommandStringLimits(jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator());
    private static final CommandOrigin REST = CommandOrigin.rest(null, RECEIVED);

    @Mock private OrderCreateCommandProcessor create;
    @Mock private ExecutionCommandProcessor execution;
    @Mock private OrderLifecycleCommandProcessor lifecycle;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderPlaceCommandProcessor place;
    @Mock private ExecutionLifecycleCommandProcessor executionLifecycle;
    @Mock private CommandLogWriter log;
    @Mock private HeldKeys heldKeys;
    @Mock private jakarta.persistence.EntityManager entityManager;
    @Mock private PlatformTransactionManager transactionManager;

    private CommandDispatcher dispatcher;
    /** Every transaction the dispatcher began, in order. */
    private final List<SimpleTransactionStatus> transactions = new ArrayList<>();

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any())).thenAnswer(invocation -> {
            SimpleTransactionStatus status = new SimpleTransactionStatus();
            transactions.add(status);
            return status;
        });
        dispatcher = new CommandDispatcher(new CommandRegistry(CommandRegistrations.types(
                create, execution, place, lifecycle, executionLifecycle, orderMapper)), log, entityManager, transactionManager,
                BeforeTransaction.NONE, heldKeys, LIMITS, JSON);
    }

    /**
     * SPEC-0138 AC-1, AC-2: the dispatcher prepares the command before its transaction begins and
     * closes the preparation after the transaction and its command-log row, even when the command fails.
     */
    @Test
    void preparesBeforeTheTransactionAndClosesAfter() {
        BeforeTransaction prepare = mock(BeforeTransaction.class);
        BeforeTransaction.Scope scope = mock(BeforeTransaction.Scope.class);
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(prepare.prepare(command)).thenReturn(scope);
        var conflict = new OptimisticLockingFailureException("order changed");
        when(lifecycle.process(command, RECEIVED)).thenThrow(conflict);
        var prepared = new CommandDispatcher(new CommandRegistry(CommandRegistrations.types(
                create, execution, place, lifecycle, executionLifecycle, orderMapper)), log, entityManager, transactionManager, prepare, heldKeys, LIMITS, JSON);

        assertThrows(OptimisticLockingFailureException.class, () -> prepared.dispatch(command, REST));

        InOrder order = inOrder(prepare, transactionManager, lifecycle, log, scope);
        order.verify(prepare).prepare(command);
        order.verify(transactionManager).getTransaction(any());
        order.verify(lifecycle).process(command, RECEIVED);
        order.verify(transactionManager).commit(rolledBack());
        order.verify(log).failed(command, REST, "ORD-1", "order changed");
        order.verify(scope).close();
    }

    /**
     * SPEC-0150 AC-4, AC-5: a string longer than its column is refused with its field and limit before
     * anything is prepared or begun, and leaves its REFUSED row.
     */
    @Test
    void anOverLongStringIsRefusedBeforeTheTransaction() {
        BeforeTransaction prepare = mock(BeforeTransaction.class);
        var bounded = new CommandDispatcher(new CommandRegistry(CommandRegistrations.types(
                create, execution, place, lifecycle, executionLifecycle, orderMapper)), log, entityManager, transactionManager, prepare, heldKeys, LIMITS, JSON);
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("C".repeat(256)).orderId("ORD-1");

        var refused = assertInstanceOf(CommandDispatch.Refused.class, bounded.dispatch(command, REST));

        assertTrue(refused.reason().matches("Validation failed: commandId: .*255.*"), refused.reason());
        assertEquals("ORD-1", refused.orderId());
        assertEquals(false, refused.isRepeat());
        verify(log).refused(command, REST, "ORD-1", refused.reason());
        verifyNoInteractions(prepare, transactionManager, lifecycle, heldKeys);
    }

    /** The template ended the transaction rolled back: commit of a rollback-only status. */
    private static TransactionStatus rolledBack() {
        return argThat(TransactionStatus::isRollbackOnly);
    }

    /** SPEC-0137 AC-3: the REFUSED row is written once the command's transaction has rolled back. */
    @Test
    void refusedRowIsWrittenAfterTheTransactionEnded() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(false).orderId("ORD-1").action(LifecycleAction.CANCEL_REQUEST)
                .errorMessage("CANCEL_REQUEST not allowed").build());

        dispatcher.dispatch(command, REST);

        InOrder order = inOrder(lifecycle, transactionManager, log);
        order.verify(lifecycle).process(command, RECEIVED);
        order.verify(transactionManager).commit(rolledBack());
        order.verify(log).refused(command, REST, "ORD-1", "CANCEL_REQUEST not allowed");
        assertEquals(1, transactions.size(), "one transaction: the row is not written inside another");
    }

    /** SPEC-0137 AC-3: the FAILED row too, and the processor's exception is rethrown as it was. */
    @Test
    void failedRowIsWrittenAfterTheTransactionEnded() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        var conflict = new OptimisticLockingFailureException("order changed");
        when(lifecycle.process(command, RECEIVED)).thenThrow(conflict);

        assertSame(conflict, assertThrows(OptimisticLockingFailureException.class, () -> dispatcher.dispatch(command, REST)));

        InOrder order = inOrder(transactionManager, log);
        order.verify(transactionManager).commit(rolledBack());
        order.verify(log).failed(command, REST, "ORD-1", "order changed");
        verify(transactionManager, never()).rollback(any());
    }

    /** SPEC-0137 AC-6: an applied command's row is written and flushed inside its transaction, which commits. */
    @Test
    void appliedRowIsWrittenInsideTheTransaction() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("ORD-1").action(LifecycleAction.CANCEL_REQUEST).eventVersion(3L).build());

        dispatcher.dispatch(command, REST);

        InOrder order = inOrder(log, entityManager, transactionManager);
        order.verify(log).applied(command, REST, "ORD-1", 3L);
        order.verify(entityManager).flush();
        order.verify(transactionManager).commit(argThat(status -> !status.isRollbackOnly()));
    }

    /**
     * SPEC-0137 AC-5: no connection, so no transaction. The failure is rethrown and nothing is
     * logged: writing a row would wait for the pool a second time (SPEC-0136).
     */
    @Test
    void noRowWhenTheTransactionCannotBegin() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        var noConnection = new CannotCreateTransactionException("Could not open JPA EntityManager for transaction");
        when(transactionManager.getTransaction(any())).thenThrow(noConnection);

        assertSame(noConnection, assertThrows(CannotCreateTransactionException.class, () -> dispatcher.dispatch(command, REST)));

        verifyNoInteractions(log, lifecycle);
    }

    /**
     * SPEC-0137 AC-6: a failing commit of an applied command is rethrown with no row, as before: the
     * change may have committed, so a FAILED row could be false.
     */
    @Test
    void commitFailureOfAnAppliedCommandLeavesNoRow() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("ORD-1").action(LifecycleAction.CANCEL_REQUEST).eventVersion(3L).build());
        var commitFailed = new TransactionSystemException("Could not commit JPA transaction");
        doThrow(commitFailed).when(transactionManager).commit(any());

        assertSame(commitFailed, assertThrows(TransactionSystemException.class, () -> dispatcher.dispatch(command, REST)));

        verify(log).applied(command, REST, "ORD-1", 3L);
        verify(log, never()).failed(any(), any(), any(), any());
        verify(log, never()).refused(any(), any(), any(), any());
    }

    /**
     * SPEC-0137: a processor that refuses marks the shared transaction rollback-only through its own
     * (participating) status: globally. Spring's commit of such a transaction throws
     * {@code UnexpectedRollbackException} unless the outer status is marked too. Here with Spring's
     * own commit logic ({@link AbstractPlatformTransactionManager}) and a transaction object that a
     * participant marks, the refusal rolls back quietly and is logged.
     */
    @Test
    void refusalAfterAGlobalRollbackOnlyRollsBackQuietly() {
        var manager = new ParticipantMarkedTransactionManager();
        var quiet = new CommandDispatcher(new CommandRegistry(CommandRegistrations.types(
                create, execution, place, lifecycle, executionLifecycle, orderMapper)), log, entityManager, manager, BeforeTransaction.NONE, heldKeys, LIMITS, JSON);
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(lifecycle.process(command, RECEIVED)).thenAnswer(invocation -> {
            manager.markedByParticipant = true;
            return ProcessorResult.builder().success(false).orderId("ORD-1").action(LifecycleAction.CANCEL_REQUEST)
                    .errorMessage("CANCEL_REQUEST not allowed").build();
        });

        assertInstanceOf(CommandDispatch.Refused.class, quiet.dispatch(command, REST));

        assertEquals(List.of("rollback"), manager.ended);
        verify(log).refused(command, REST, "ORD-1", "CANCEL_REQUEST not allowed");
    }

    /**
     * SPEC-0137 (design D5, revised): when the rollback after a refusal fails, the REFUSED row is
     * still written, and the rollback's failure is what the caller gets, as before the change.
     */
    @Test
    void rollbackFailureAfterARefusalStillLogsTheRefusal() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(false).orderId("ORD-1").action(LifecycleAction.CANCEL_REQUEST)
                .errorMessage("CANCEL_REQUEST not allowed").build());
        var rollbackFailed = new TransactionSystemException("Could not roll back JPA transaction");
        doThrow(rollbackFailed).when(transactionManager).commit(any());

        assertSame(rollbackFailed, assertThrows(TransactionSystemException.class, () -> dispatcher.dispatch(command, REST)));

        verify(log).refused(command, REST, "ORD-1", "CANCEL_REQUEST not allowed");
        verify(log, never()).failed(any(), any(), any(), any());
    }

    /** A transaction manager whose transaction a participant can mark rollback-only, as JPA's can. */
    private static final class ParticipantMarkedTransactionManager
            extends org.springframework.transaction.support.AbstractPlatformTransactionManager {
        boolean markedByParticipant;
        final List<String> ended = new ArrayList<>();

        @Override
        protected Object doGetTransaction() {
            return new org.springframework.transaction.support.SmartTransactionObject() {
                @Override
                public boolean isRollbackOnly() {
                    return markedByParticipant;
                }

                @Override
                public void flush() {
                }
            };
        }

        @Override
        protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {
            ended.add("commit");
        }

        @Override
        protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) {
            ended.add("rollback");
        }
    }

    /**
     * SPEC-0137 (design D5): when the rollback after a failure fails too, the command's own failure is
     * still logged and rethrown, with the rollback's failure attached.
     */
    @Test
    void rollbackFailureStillLogsTheFailure() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        var boom = new IllegalStateException("database down");
        when(lifecycle.process(command, RECEIVED)).thenThrow(boom);
        var rollbackFailed = new TransactionSystemException("Could not roll back JPA transaction");
        doThrow(rollbackFailed).when(transactionManager).commit(any());

        assertSame(boom, assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(command, REST)));

        assertEquals(List.of(rollbackFailed), List.of(boom.getSuppressed()));
        verify(log).failed(command, REST, "ORD-1", "database down");
    }

    @Test
    void appliedLifecycleCommandIsLoggedWithItsEventVersion() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("C-1").orderId("ORD-1");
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
        var command = new OrderAcceptCmd().type("OrderAcceptCmd").commandId("CMD-1").orderId("ORD-2");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-2").resultId("ORD-2").action(LifecycleAction.ACCEPT).eventVersion(2L).build());

        var applied = assertInstanceOf(CommandDispatch.Applied.class, dispatcher.dispatch(command, REST));

        assertEquals("Order accepted successfully: ORD-2", applied.message());
    }

    @Test
    void refusedCommandIsLoggedAsRefusedWithItsReason() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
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
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("C-1").orderId("ORD-1");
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
        CommandOrigin kafka = CommandOrigin.kafka("exchange-simulator", RECEIVED, null);

        assertSame(missing, assertThrows(IllegalArgumentException.class, () -> dispatcher.dispatch(command, kafka)));

        verify(log).failed(command, kafka, "ORD-404", "Order not found for orderId: ORD-404");
        assertEquals(CommandSource.KAFKA, kafka.source());
        assertEquals("exchange-simulator", kafka.principal());
    }

    /** SPEC-0134: the FAILED reason of a pipeline fault names the task and the cause, once. */
    @Test
    void pipelineFaultIsLoggedAsFailedWithItsCauseOnce() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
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
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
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
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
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
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("ORD-1").action(LifecycleAction.CANCEL_REQUEST).eventVersion(3L).build());
        var broken = new jakarta.persistence.PersistenceException("could not write");
        org.mockito.Mockito.doThrow(broken).when(entityManager).flush();

        assertSame(broken, assertThrows(RuntimeException.class, () -> dispatcher.dispatch(command, REST)));

        verify(log).failed(eq(command), eq(REST), eq("ORD-1"), anyString());
    }

    @Test
    void concurrencyConflictIsLoggedAsFailedAndRethrown() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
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
        var partial = new CommandDispatcher(new CommandRegistry(withoutClose), log, entityManager, transactionManager, BeforeTransaction.NONE, heldKeys, LIMITS, JSON);
        var command = new OrderCloseCmd().type("OrderCloseCmd").commandId("CMD-1").orderId("ORD-1");

        var unsupported = assertInstanceOf(CommandDispatch.Unsupported.class, partial.dispatch(command, REST));

        assertEquals("Command type not yet implemented: OrderCloseCmd", unsupported.message());
        // Without an entry nothing knows where the type keeps its order id.
        assertEquals(null, unsupported.orderId());
        verify(log).refused(command, REST, null, "Command type not yet implemented: OrderCloseCmd");
        verifyNoInteractions(create, execution, place, lifecycle, executionLifecycle);
    }

    // ---- SPEC-0141: one line at INFO or above per command ------------------------------------------

    private static final String CAUSE = "canceling statement due to lock timeout";

    @Test
    void anAppliedCommandLogsOneInfoLineAfterTheCommit() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("C-1").orderId("ORD-1").correlationId("R-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(applied("ORD-1", 3L));

        CommandPathLog.Line line = onlyLine(() -> dispatcher.dispatch(command, REST));

        assertEquals(Level.INFO, line.level());
        assertEquals("OrderCancelRequestCmd applied: orderId=ORD-1 version=3 state=LIVE", line.message());
        assertEquals(java.util.Map.of("commandType", "OrderCancelRequestCmd", "commandId", "C-1",
                "correlationId", "R-1", "orderId", "ORD-1"), line.mdc());
    }

    /** The change may not be stored, so it is not reported as applied. */
    @Test
    void aFailedCommitIsLoggedAsAFailureNotAsApplied() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(applied("ORD-1", 3L));
        doThrow(new TransactionSystemException("Could not commit JPA transaction")).when(transactionManager).commit(any());

        CommandPathLog.Line line = onlyLine(() -> assertThrows(TransactionSystemException.class, () -> dispatcher.dispatch(command, REST)));

        assertEquals(Level.ERROR, line.level());
        assertEquals("OrderCancelRequestCmd failed: orderId=ORD-1 cause=Could not commit JPA transaction", line.message());
    }

    /** AC-3. The reason can quote what a client sent; it stays on one line. */
    @Test
    void aRefusalLogsOneWarnWithItsReason() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(false).orderId("ORD-1").action(LifecycleAction.CANCEL_REQUEST).errorMessage("not allowed:\n  in state CXL").build());

        CommandPathLog.Line line = onlyLine(() -> dispatcher.dispatch(command, REST));

        assertEquals(Level.WARN, line.level());
        assertEquals("OrderCancelRequestCmd refused: orderId=ORD-1 reason=not allowed: in state CXL", line.message());
        assertEquals(null, line.throwable());
    }

    @Test
    void aCreateThatIsNotAppliedIsNamedByItsClOrdId() {
        var order = new org.example.common.model.cmd.Order().clOrdId("CL-1");
        var command = new OrderCreateCmd().type("OrderCreateCmd").order(order);
        when(create.process(command, RECEIVED)).thenReturn(ProcessorResult.builder().success(false).errorMessage("no price").build());
        assertEquals("OrderCreateCmd refused: orderId=- clOrdId=CL-1 reason=no price", onlyLine(() -> dispatcher.dispatch(command, REST)).message());

        order.orderId("ORD-9"); // the client may choose the id
        CommandPathLog.Line named = onlyLine(() -> dispatcher.dispatch(command, REST));
        assertEquals("OrderCreateCmd refused: orderId=ORD-9 clOrdId=CL-1 reason=no price", named.message());
        assertEquals("ORD-9", named.mdc().get("orderId"));

        when(create.process(command, RECEIVED)).thenThrow(new IllegalStateException("a bug"));
        assertEquals("OrderCreateCmd failed: orderId=ORD-9 clOrdId=CL-1 cause=a bug",
                onlyLine(() -> assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(command, REST))).message());
    }

    @Test
    void aRefusedCreateHasNoOrderId() {
        var command = new OrderCreateCmd().type("OrderCreateCmd");
        when(create.process(command, RECEIVED)).thenReturn(ProcessorResult.builder().success(false).errorMessage("no account").build());

        assertEquals("OrderCreateCmd refused: orderId=- reason=no account", onlyLine(() -> dispatcher.dispatch(command, REST)).message());
    }

    /** AC-4. */
    @Test
    void aRepeatLogsOneInfoLine() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("C-1").orderId("ORD-1");
        when(lifecycle.process(command, RECEIVED)).thenReturn(ProcessorResult.builder()
                .success(false).duplicate(true).orderId("ORD-1").action(LifecycleAction.CANCEL_REQUEST)
                .errorMessage("Duplicate command C-1 for order ORD-1").build());

        CommandPathLog.Line line = onlyLine(() -> dispatcher.dispatch(command, REST));

        assertEquals(Level.INFO, line.level());
        assertEquals("OrderCancelRequestCmd repeated: orderId=ORD-1 commandId=C-1 reason=Duplicate command C-1 for order ORD-1", line.message());
    }

    @Test
    void anUnsupportedTypeLogsOneWarn() {
        List<CommandType<?, ?>> withoutClose = CommandRegistrations.types(create, execution, place, lifecycle, executionLifecycle, orderMapper)
                .stream().filter(type -> type.model() != OrderCloseCmd.class).toList();
        var partial = new CommandDispatcher(new CommandRegistry(withoutClose), log, entityManager, transactionManager, BeforeTransaction.NONE, heldKeys, LIMITS, JSON);

        CommandPathLog.Line line = onlyLine(() -> partial.dispatch(new OrderCloseCmd().type("OrderCloseCmd").commandId("CMD-1").orderId("ORD-1"), REST));

        assertEquals(Level.WARN, line.level());
        assertEquals("OrderCloseCmd refused: orderId=- reason=Command type not yet implemented: OrderCloseCmd", line.message());
    }

    /** AC-5. */
    @Test
    void aFaultLogsOneErrorWithItsStackTrace() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        var fault = new org.example.oms.service.PipelineFaultException(
                "OrderCancelPipeline", "PublishOrderEventTask", new QueryTimeoutException("statement timeout"));
        when(lifecycle.process(command, RECEIVED)).thenThrow(fault);

        CommandPathLog.Line line = onlyLine(() -> assertThrows(RuntimeException.class, () -> dispatcher.dispatch(command, REST)));

        assertEquals(Level.ERROR, line.level());
        assertEquals("OrderCancelRequestCmd failed: orderId=ORD-1 cause=PublishOrderEventTask of OrderCancelPipeline failed: statement timeout",
                line.message());
        assertEquals(fault.getClass().getName(), line.throwable());
    }

    /** AC-6. */
    @Test
    void aConcurrencyFailureLogsOneWarnWithoutStackTrace() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(lifecycle.process(command, RECEIVED)).thenThrow(new org.springframework.dao.CannotAcquireLockException(
                "could not execute statement", new java.sql.SQLException(CAUSE)));

        CommandPathLog.Line line = onlyLine(() -> assertThrows(RuntimeException.class, () -> dispatcher.dispatch(command, REST)));

        assertEquals(Level.WARN, line.level());
        assertEquals("OrderCancelRequestCmd lost to a concurrent command: orderId=ORD-1 cause=SQLException: " + CAUSE, line.message());
        assertEquals(null, line.throwable());
    }

    /** AC-8. */
    @Test
    void theNextCommandOnTheThreadStartsWithoutTheFirstOnesIds() {
        var first = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("C-1").orderId("ORD-1").correlationId("R-1");
        var second = new OrderCreateCmd().type("OrderCreateCmd");
        when(lifecycle.process(first, RECEIVED)).thenThrow(new IllegalStateException("database down"));
        List<java.util.Map<String, String>> duringSecond = new ArrayList<>();
        when(create.process(second, RECEIVED)).thenAnswer(invocation -> {
            duringSecond.add(org.slf4j.MDC.getCopyOfContextMap());
            return applied("ORD-2", 1L);
        });

        assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(first, REST));
        for (String key : List.of("commandType", "commandId", "correlationId", "orderId")) {
            assertEquals(null, org.slf4j.MDC.get(key), key + " is gone after the first command");
        }
        dispatcher.dispatch(second, REST);

        assertEquals(List.of(java.util.Map.of("commandType", "OrderCreateCmd")), duringSecond);
    }

    private static ProcessorResult applied(String orderId, long version) {
        return ProcessorResult.builder().success(true).orderId(orderId).resultId(orderId).action(LifecycleAction.CANCEL_REQUEST)
                .eventVersion(version).order(Order.builder().orderId(orderId).state(org.example.common.model.State.LIVE).build()).build();
    }

    /** The one line the command path logs at INFO or above while the action runs. */
    private static CommandPathLog.Line onlyLine(Runnable action) {
        try (CommandPathLog captured = new CommandPathLog().start()) {
            action.run();
            List<CommandPathLog.Line> lines = captured.infoAndAbove();
            assertEquals(1, lines.size(), () -> "one line per command: " + lines);
            return lines.getFirst();
        }
    }

    /** SPEC-0149 AC-2: a command of a held order is not routed; it is REFUSED in the log, and a WARN line. */
    @Test
    void aHeldCommandIsRefusedBeforeItsProcessor() {
        var command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1");
        when(heldKeys.heldBehind("ORD-1", REST)).thenReturn(java.util.Optional.of(new RecordPosition("commands", 2, 7L)));

        CommandPathLog.Line line = onlyLine(() -> assertThrows(KeyHeldException.class, () -> dispatcher.dispatch(command, REST)));

        verifyNoInteractions(lifecycle);
        assertTrue(transactions.getFirst().isRollbackOnly());
        verify(log).refused(command, REST, "ORD-1", "Held behind commands/2/7");
        verify(log, never()).failed(any(), any(), any(), any());
        assertEquals(ch.qos.logback.classic.Level.WARN, line.level());
        assertEquals("OrderCancelRequestCmd held: orderId=ORD-1 behind=commands/2/7", line.message());
    }
}
