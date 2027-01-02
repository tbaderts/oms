package org.omslab.core.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.stream.Stream;

import org.apache.avro.specific.SpecificRecord;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.ExecutionCreateCmd;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.common.model.cmd.OrderCancelCmd;
import org.omslab.common.model.cmd.OrderCancelRejectCmd;
import org.omslab.common.model.cmd.OrderCancelRequestCmd;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.model.cmd.OrderRejectCmd;
import org.omslab.common.model.msg.CommandHeader;
import org.omslab.common.model.msg.QuoteCreateCmd;
import org.omslab.common.orchestration.TaskOrchestrator;
import org.omslab.core.service.PipelineFaultException;
import org.omslab.core.service.ProcessorResult;
import org.omslab.core.service.execution.tasks.PersistExecutionTask;
import org.omslab.core.service.tree.TreeLock;
import org.omslab.core.testsupport.MockedProcessors;
import org.omslab.core.mapper.CommandHeaderMapper;
import org.omslab.core.mapper.OrderMapper;
import org.omslab.core.model.CommandSource;
import org.omslab.core.service.command.CommandDispatch;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.command.NoTransactions;
import org.omslab.core.service.command.CommandRegistrations;
import org.omslab.core.service.command.CommandRegistry;
import org.omslab.core.service.place.OrderPlaceCommandProcessor;
import org.omslab.core.service.commandlog.CommandLogWriter;
import org.omslab.core.service.lifecycle.LifecycleAction;
import org.omslab.core.service.command.OrderCreateCommandProcessor;
import org.omslab.core.service.execution.ExecutionCommandProcessor;
import org.omslab.core.service.lifecycle.OrderLifecycleCommandProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.QueryTimeoutException;

import ch.qos.logback.classic.Logger;
import jakarta.persistence.EntityManager;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** Dispatch of bare command records (SPEC-0025): one handler per record, the header on every command. */
@ExtendWith(MockitoExtension.class)
class CommandListenerTest {

    private static final Instant SENT_AT = Instant.parse("2026-11-01T10:15:30.123456Z");

    @Mock private OrderMapper orderMapper;
    @Spy private CommandHeaderMapper commandHeaderMapper = new CommandHeaderMapper();
    @Mock private CommandDecoder commandDecoder;
    @Mock private OrderCreateCommandProcessor orderCreateCommandProcessor;
    @Mock private ExecutionCommandProcessor executionCommandProcessor;
    @Mock private OrderLifecycleCommandProcessor orderLifecycleCommandProcessor;
    @Spy private MeterRegistry meterRegistry = new SimpleMeterRegistry();

    @Mock private CommandLogWriter commandLogWriter;
    @Mock private org.omslab.core.service.command.HeldKeys heldKeys;
    @Mock private org.omslab.core.service.execution.ExecutionLifecycleCommandProcessor executionLifecycleCommandProcessor;
    @Mock private OrderPlaceCommandProcessor orderPlaceCommandProcessor;

    private CommandListener commandListener;

    /** The real dispatcher over mocked processors: mapping, routing and counting are exercised together. */
    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        commandListener = new CommandListener(
                registry(),
                commandHeaderMapper,
                commandDecoder,
                new CommandDispatcher(
                        registry(),
                        commandLogWriter, mock(EntityManager.class), NoTransactions.manager(), org.omslab.core.service.command.BeforeTransaction.NONE, heldKeys, new org.omslab.core.service.command.CommandStringLimits(jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator()), tools.jackson.databind.json.JsonMapper.builder().build()), heldKeys,
                meterRegistry);
    }

    private CommandRegistry registry() {
        return new CommandRegistry(CommandRegistrations.types(
                orderCreateCommandProcessor, executionCommandProcessor, orderPlaceCommandProcessor,
                orderLifecycleCommandProcessor, executionLifecycleCommandProcessor, orderMapper));
    }

    static CommandHeader header(String commandId) {
        return CommandHeader.newBuilder()
                .setCommandId(commandId)
                .setCorrelationId("ROOT-1")
                .setCausationId("ORD-1:3")
                .setSentAt(SENT_AT)
                .setProducer("oms-exchange-simulator")
                .build();
    }

    /** The header fields every mapped command must carry. */
    private static boolean hasHeader(Command cmd, String type, String commandId) {
        return type.equals(cmd.getType())
                && "1.0.0".equals(cmd.getApiVersion())
                && commandId.equals(cmd.getCommandId())
                && "ROOT-1".equals(cmd.getCorrelationId())
                && "ORD-1:3".equals(cmd.getCausationId())
                && OffsetDateTime.ofInstant(SENT_AT, ZoneOffset.UTC).equals(cmd.getSentAt());
    }

    @Test
    void orderCreate_isDelegatedWithItsHeader() {
        org.omslab.common.model.msg.Order avroOrder = new org.omslab.common.model.msg.Order();
        org.omslab.common.model.cmd.Order mappedOrder = new org.omslab.common.model.cmd.Order().clOrdId("C1");
        when(orderMapper.toCmdOrder(avroOrder)).thenReturn(mappedOrder);
        when(orderCreateCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-1").resultId("ORD-1").build());

        commandListener.handle(new org.omslab.common.model.msg.OrderCreateCmd(header("c-create"), avroOrder), Instant.now(), null);

        verify(orderCreateCommandProcessor).process(
                argThat(cmd -> cmd instanceof OrderCreateCmd c && hasHeader(c, "OrderCreateCmd", "c-create") && c.getOrder() == mappedOrder),
                notNull());
    }

    /**
     * SPEC-0034 AC-5: the Avro Order keeps sessionId nullable, so the Kafka path still relies on the
     * processor to reject it. That rejection is not a fault: it is acknowledged, not thrown to the DLT.
     */
    @Test
    void rejectedOrderCreate_isAcknowledgedNotThrown() {
        when(orderMapper.toCmdOrder(any(org.omslab.common.model.msg.Order.class)))
                .thenReturn(new org.omslab.common.model.cmd.Order().sessionId(null).clOrdId("C1"));
        when(orderCreateCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(false).errorMessage("SessionId is required").build());

        assertDoesNotThrow(() -> commandListener.handle(
                new org.omslab.common.model.msg.OrderCreateCmd(header("c-1"), new org.omslab.common.model.msg.Order()), Instant.now(), null));
    }

    @Test
    void orderAccept_isDelegatedWithItsHeader() {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-2").resultId("ORD-2").action(LifecycleAction.ACCEPT).build());

        commandListener.handle(new org.omslab.common.model.msg.OrderAcceptCmd(header("c-ack"), "ORD-2"), Instant.now(), null);

        verify(orderLifecycleCommandProcessor).process(
                argThat(cmd -> cmd instanceof OrderAcceptCmd c && "ORD-2".equals(c.getOrderId()) && hasHeader(c, "OrderAcceptCmd", "c-ack")),
                notNull());
        // SPEC-0046 AC-3: logged as a Kafka command sent by the header's producer.
        verify(commandLogWriter).applied(
                argThat(cmd -> cmd instanceof OrderAcceptCmd),
                argThat(origin -> origin.source() == CommandSource.KAFKA && "oms-exchange-simulator".equals(origin.principal())),
                eq("ORD-2"),
                any());
        verify(orderCreateCommandProcessor, never()).process(any(), any());
    }

    @Test
    void executionCreate_isDelegatedWithItsHeader() {
        // A real Avro record: converting it with Jackson fails on getSchema(), which is why the
        // listener maps it explicitly.
        org.omslab.common.model.msg.Execution avroExecution =
                org.omslab.common.model.msg.Execution.newBuilder().setExecId("EX-1").setOrderId("ORD-1").build();
        org.omslab.common.model.cmd.Execution mappedExecution =
                new org.omslab.common.model.cmd.Execution().execId("EX-1").orderId("ORD-1");
        org.omslab.common.model.Execution execution = mock(org.omslab.common.model.Execution.class);
        ProcessorResult result = ProcessorResult.builder().success(true).orderId("ORD-1").resultId("EX-1").build();

        when(orderMapper.toCmdExecution(avroExecution)).thenReturn(mappedExecution);
        when(orderMapper.toExecution(mappedExecution)).thenReturn(execution);
        when(executionCommandProcessor.process(eq(execution), any())).thenReturn(result);

        commandListener.handle(new org.omslab.common.model.msg.ExecutionCreateCmd(header("c-fill"), avroExecution), Instant.now(), null);

        verify(executionCommandProcessor).process(
                eq(execution),
                argThat(cmd -> cmd instanceof ExecutionCreateCmd c
                        && hasHeader(c, "ExecutionCreateCmd", "c-fill")
                        && c.getExecution() == mappedExecution));
    }

    @Test
    void eachLifecycleCommand_isDelegatedWithItsFieldsAndHeaderCommandId() {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-5").resultId("ORD-5").build());

        commandListener.handle(new org.omslab.common.model.msg.OrderRejectCmd(header("C-REJ"), "ORD-5", "Unknown symbol"), Instant.now(), null);
        commandListener.handle(new org.omslab.common.model.msg.OrderCancelCmd(header("C-CXL"), "ORD-5", null), Instant.now(), null);
        commandListener.handle(new org.omslab.common.model.msg.OrderCancelRequestCmd(header("C-CR"), "ORD-5"), Instant.now(), null);
        commandListener.handle(new org.omslab.common.model.msg.OrderCancelRejectCmd(header("C-CXLREJ"), "ORD-5", "Unknown order"), Instant.now(), null);

        verify(orderLifecycleCommandProcessor).process(
                argThat(cmd -> cmd instanceof OrderRejectCmd c
                        && "ORD-5".equals(c.getOrderId()) && "Unknown symbol".equals(c.getText()) && hasHeader(c, "OrderRejectCmd", "C-REJ")),
                notNull());
        verify(orderLifecycleCommandProcessor).process(
                argThat(cmd -> cmd instanceof OrderCancelCmd c && "ORD-5".equals(c.getOrderId()) && hasHeader(c, "OrderCancelCmd", "C-CXL")),
                notNull());
        verify(orderLifecycleCommandProcessor).process(
                argThat(cmd -> cmd instanceof OrderCancelRequestCmd c
                        && "ORD-5".equals(c.getOrderId()) && hasHeader(c, "OrderCancelRequestCmd", "C-CR")),
                notNull());
        verify(orderLifecycleCommandProcessor).process(
                argThat(cmd -> cmd instanceof OrderCancelRejectCmd c
                        && "ORD-5".equals(c.getOrderId()) && "Unknown order".equals(c.getText()) && hasHeader(c, "OrderCancelRejectCmd", "C-CXLREJ")),
                notNull());
    }

    // SPEC-0029
    /** SPEC-0023: the venue's replace confirmation and a replace request arrive over Kafka. */
    @Test
    void replaceRequestAndReplace_areDelegatedWithTheirFieldsAndHeader() {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-9").resultId("ORD-9").build());

        commandListener.handle(new org.omslab.common.model.msg.OrderReplaceRequestCmd(
                header("C-REPLREQ"), "ORD-9", new java.math.BigDecimal("80"), new java.math.BigDecimal("172")), Instant.now(), null);
        commandListener.handle(new org.omslab.common.model.msg.OrderReplaceCmd(header("C-REPL"), "ORD-9", "Replaced"), Instant.now(), null);

        verify(orderLifecycleCommandProcessor).process(
                argThat(cmd -> cmd instanceof org.omslab.common.model.cmd.OrderReplaceRequestCmd c
                        && "ORD-9".equals(c.getOrderId())
                        && new java.math.BigDecimal("80").compareTo(c.getOrderQty()) == 0
                        && new java.math.BigDecimal("172").compareTo(c.getPrice()) == 0
                        && hasHeader(c, "OrderReplaceRequestCmd", "C-REPLREQ")),
                notNull());
        verify(orderLifecycleCommandProcessor).process(
                argThat(cmd -> cmd instanceof org.omslab.common.model.cmd.OrderReplaceCmd c
                        && "ORD-9".equals(c.getOrderId()) && "Replaced".equals(c.getText())
                        && hasHeader(c, "OrderReplaceCmd", "C-REPL")),
                notNull());
        assertEquals(1.0, consumed("OrderReplaceRequestCmd", "applied"));
        assertEquals(1.0, consumed("OrderReplaceCmd", "applied"));
    }

    /** SPEC-0030: bust, whack and correction are mapped to the command API models with their header. */
    @Test
    void executionLifecycleCommands_areMappedWithTheirFieldsAndHeader() {
        var processor = executionLifecycleCommandProcessor;
        when(processor.process(any(), any())).thenReturn(
                ProcessorResult.builder()
                        .success(true).orderId("ORD-7").resultId("E1").build());
        commandListener.handle(new org.omslab.common.model.msg.ExecutionBustCmd(header("C-BUST"), "E1", "ORD-7"), Instant.now(), null);
        commandListener.handle(new org.omslab.common.model.msg.ExecutionWhackCmd(header("C-WHACK"), "E2", "ORD-7"), Instant.now(), null);
        commandListener.handle(new org.omslab.common.model.msg.ExecutionCorrectCmd(header("C-CORR"), "ORD-7", "E3", "E3-C",
                new java.math.BigDecimal("50"), new java.math.BigDecimal("171"), null), Instant.now(), null);

        verify(processor).process(argThat(cmd -> cmd instanceof org.omslab.common.model.cmd.ExecutionBustCmd c
                && "ORD-7".equals(c.getOrderId()) && "E1".equals(c.getExecutionId()) && hasHeader(c, "ExecutionBustCmd", "C-BUST")), notNull());
        verify(processor).process(argThat(cmd -> cmd instanceof org.omslab.common.model.cmd.ExecutionWhackCmd c
                && "ORD-7".equals(c.getOrderId()) && "E2".equals(c.getExecutionId()) && hasHeader(c, "ExecutionWhackCmd", "C-WHACK")), notNull());
        verify(processor).process(argThat(cmd -> cmd instanceof org.omslab.common.model.cmd.ExecutionCorrectCmd c
                && "ORD-7".equals(c.getOrderId()) && "E3".equals(c.getExecRefId()) && "E3-C".equals(c.getExecId())
                && new java.math.BigDecimal("50").compareTo(c.getLastQty()) == 0
                && new java.math.BigDecimal("171").compareTo(c.getLastPx()) == 0
                && hasHeader(c, "ExecutionCorrectCmd", "C-CORR")), notNull());
    }

    @Test
    void expireAndClose_areDelegatedWithTheirFieldsAndHeader() {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-8").resultId("ORD-8").build());

        commandListener.handle(new org.omslab.common.model.msg.OrderExpireCmd(header("C-EXP"), "ORD-8", "Time in force expired"), Instant.now(), null);
        commandListener.handle(new org.omslab.common.model.msg.OrderCloseCmd(header("C-CLOSE"), "ORD-8", "End of day"), Instant.now(), null);

        verify(orderLifecycleCommandProcessor).process(
                argThat(cmd -> cmd instanceof org.omslab.common.model.cmd.OrderExpireCmd c
                        && "ORD-8".equals(c.getOrderId()) && "Time in force expired".equals(c.getText())
                        && hasHeader(c, "OrderExpireCmd", "C-EXP")),
                notNull());
        verify(orderLifecycleCommandProcessor).process(
                argThat(cmd -> cmd instanceof org.omslab.common.model.cmd.OrderCloseCmd c
                        && "ORD-8".equals(c.getOrderId()) && "End of day".equals(c.getText())
                        && hasHeader(c, "OrderCloseCmd", "C-CLOSE")),
                notNull());
        assertEquals(1.0, consumed("OrderExpireCmd", "applied"));
        assertEquals(1.0, consumed("OrderCloseCmd", "applied"));
    }

    @Test
    void refusedLifecycleCommand_isAcknowledged() {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(false).orderId("ORD-6")
                        .errorMessage("CANCEL not allowed for order ORD-6 in state CXL/CXL").build());

        // A client's request that the rules refuse: returning normally lets the container commit
        // the offset instead of retrying a command that can never succeed. (A refused fact of the
        // venue is kept instead: refusalIsKeptExactlyForVenueFacts, SPEC-0135.)
        assertDoesNotThrow(() -> commandListener.handle(
                new org.omslab.common.model.msg.OrderCancelRequestCmd(header("C-6"), "ORD-6"), Instant.now(), null));
    }

    static final java.util.Set<String> KEPT = java.util.Set.of(
            "ExecutionCreateCmd", "OrderAcceptCmd", "OrderRejectCmd", "OrderCancelCmd", "OrderCancelRejectCmd",
            "OrderReplaceCmd");

    /**
     * SPEC-0135 AC-3, AC-7: a refusal that is not a repeat leaves the listener as
     * {@link VenueFactRefusedException} exactly for the six types the venue reports its facts with, so
     * the error handler dead-letters it; for the other nine it is acknowledged. Either way it is
     * counted refused, never failed.
     */
    @ParameterizedTest
    @MethodSource("registeredRecords")
    void refusalIsKeptExactlyForVenueFacts(SpecificRecord record) {
        String type = record.getClass().getSimpleName();
        lenient().when(orderMapper.toCmdOrder(any(org.omslab.common.model.msg.Order.class)))
                .thenReturn(new org.omslab.common.model.cmd.Order().clOrdId("C1"));
        lenient().when(orderMapper.toCmdExecution(any(org.omslab.common.model.msg.Execution.class)))
                .thenReturn(new org.omslab.common.model.cmd.Execution().execId("E1").orderId("ORD-1"));
        CommandDispatcher dispatcher = mock(CommandDispatcher.class);
        when(dispatcher.dispatch(any(), any())).thenReturn(
                new CommandDispatch.Refused("ORD-1", "not allowed in state EXP", false, "C-" + type, "refused: not allowed in state EXP"));
        CommandListener listener = new CommandListener(registry(), commandHeaderMapper, commandDecoder, dispatcher, heldKeys, meterRegistry);

        if (KEPT.contains(type)) {
            VenueFactRefusedException kept =
                    assertThrows(VenueFactRefusedException.class, () -> listener.handle(record, Instant.now(), null));
            assertEquals(type, kept.getType());
            assertEquals("ORD-1", kept.getOrderId());
            assertEquals("C-" + type, kept.getCommandId());
            assertEquals("not allowed in state EXP", kept.getReason());
            assertEquals(type + " refused: not allowed in state EXP", kept.getMessage());
            assertNull(kept.getCause(), "the root cause the dead-letter counter is tagged with");
        } else {
            assertDoesNotThrow(() -> listener.handle(record, Instant.now(), null));
        }
        assertEquals(1.0, consumed(type, "refused"));
        assertEquals(0.0, consumed(type, "failed"));
        assertNull(MDC.get("commandId"), "the MDC is cleared either way");
    }

    /**
     * SPEC-0135 AC-4: a repeat of an applied fact is acknowledged also for a kept type: a commandId the
     * order applied, and a fill whose execId is stored.
     */
    @Test
    void repeatOfAKeptTypeIsAcknowledged() {
        lenient().when(orderMapper.toCmdExecution(any(org.omslab.common.model.msg.Execution.class)))
                .thenReturn(new org.omslab.common.model.cmd.Execution().execId("E1").orderId("ORD-1"));
        CommandDispatcher dispatcher = mock(CommandDispatcher.class);
        when(dispatcher.dispatch(any(), any())).thenReturn(
                new CommandDispatch.Refused("ORD-1", "Duplicate command C-1 for order ORD-1", true, "C-1", "duplicate"),
                new CommandDispatch.Refused("ORD-1", "Execution already applied: orderId=ORD-1, execId=E1", false, "C-2",
                        "already applied", false, true));
        CommandListener listener = new CommandListener(registry(), commandHeaderMapper, commandDecoder, dispatcher, heldKeys, meterRegistry);
        SpecificRecord fill = sample(org.omslab.common.model.msg.ExecutionCreateCmd.class);

        assertDoesNotThrow(() -> listener.handle(fill, Instant.now(), null));
        assertDoesNotThrow(() -> listener.handle(fill, Instant.now(), null));

        assertEquals(2.0, consumed("ExecutionCreateCmd", "refused"));
    }

    /**
     * A command type without a handler is a contract problem, not something to shrug off: throwing
     * routes it to the dead-letter topic, with its original bytes (SPEC-0025 AC-4).
     */
    @Test
    void unhandledCommandType_throwsSoItReachesTheDlt() {
        QuoteCreateCmd quote = new QuoteCreateCmd(header("c-q"), new org.omslab.common.model.msg.Quote());

        assertThrows(IllegalArgumentException.class, () -> commandListener.handle(quote, Instant.now(), null));

        verify(orderCreateCommandProcessor, never()).process(any(), any());
        verify(orderLifecycleCommandProcessor, never()).process(any(), any());
    }

    @Test
    void consume_decodesTheRecordAndDispatchesIt() {
        byte[] bytes = {0, 0, 0, 0, 1, 2};
        when(commandDecoder.decode("commands", bytes))
                .thenReturn(new org.omslab.common.model.msg.OrderAcceptCmd(header("c-ack"), "ORD-2"));
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-2").resultId("ORD-2").action(LifecycleAction.ACCEPT).build());

        commandListener.consume(new ConsumerRecord<>("commands", 0, 0L, "ORD-2", bytes));

        verify(orderLifecycleCommandProcessor).process(argThat(cmd -> cmd instanceof OrderAcceptCmd c && "ORD-2".equals(c.getOrderId())), notNull());
    }

    /** SPEC-0046 AC-6: a duplicate is a refusal: acknowledged, counted refused, never thrown to the DLT. */
    @Test
    void duplicateIsAcknowledgedAndCountedRefused() {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(false).duplicate(true).orderId("ORD-9")
                        .errorMessage("Duplicate command C-9 for order ORD-9").build());

        assertDoesNotThrow(() -> commandListener.handle(
                new org.omslab.common.model.msg.OrderCancelCmd(header("C-9"), "ORD-9", null), Instant.now(), null));

        assertEquals(1.0, consumed("OrderCancelCmd", "refused"));
        verify(commandLogWriter).refused(any(), any(), eq("ORD-9"), eq("Duplicate command C-9 for order ORD-9"));
    }

    /**
     * SPEC-0134 AC-1: a task that throws inside the fill pipeline is a fault, not a refusal. Through the
     * real dispatcher, processor and orchestrator it leaves the listener as an exception, so the
     * container does not acknowledge the record and the error policy retries or dead-letters it.
     */
    @Test
    void taskFaultLeavesTheListenerAndCountsFailed() throws Exception {
        var built = MockedProcessors.build(ExecutionCommandProcessor.class, new TaskOrchestrator());
        when(built.dependency(TreeLock.class).lock("ORD-9")).thenReturn(java.util.Optional.of(new TreeLock.Locked(
                org.omslab.common.model.Order.builder().orderId("ORD-9").build(), null)));
        QueryTimeoutException timeout = new QueryTimeoutException("statement cancelled");
        doThrow(timeout).when(built.dependency(PersistExecutionTask.class)).execute(any());
        CommandRegistry registry = new CommandRegistry(CommandRegistrations.types(
                orderCreateCommandProcessor, built.processor(), orderPlaceCommandProcessor,
                orderLifecycleCommandProcessor, executionLifecycleCommandProcessor, orderMapper));
        CommandListener listener = new CommandListener(
                registry, commandHeaderMapper, commandDecoder,
                new CommandDispatcher(registry, commandLogWriter, mock(EntityManager.class), NoTransactions.manager(), org.omslab.core.service.command.BeforeTransaction.NONE, heldKeys, new org.omslab.core.service.command.CommandStringLimits(jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator()), tools.jackson.databind.json.JsonMapper.builder().build()), heldKeys, meterRegistry);
        org.omslab.common.model.msg.Execution avroExecution =
                org.omslab.common.model.msg.Execution.newBuilder().setExecId("EX-9").setOrderId("ORD-9").build();
        org.omslab.common.model.cmd.Execution mappedExecution =
                new org.omslab.common.model.cmd.Execution().execId("EX-9").orderId("ORD-9");
        when(orderMapper.toCmdExecution(avroExecution)).thenReturn(mappedExecution);
        when(orderMapper.toExecution(mappedExecution)).thenReturn(
                org.omslab.common.model.Execution.builder().orderId("ORD-9").execId("EX-9").build());

        PipelineFaultException fault = assertThrows(PipelineFaultException.class, () -> listener.handle(
                new org.omslab.common.model.msg.ExecutionCreateCmd(header("c-fault"), avroExecution), Instant.now(), null));

        assertSame(timeout, fault.getCause(), "the cause the error policy classifies");
        assertEquals(1.0, consumed("ExecutionCreateCmd", "failed"));
        assertEquals(0.0, consumed("ExecutionCreateCmd", "refused"), "not acknowledged as a refusal");
        verify(commandLogWriter).failed(any(), any(), eq("ORD-9"), any());
        verify(commandLogWriter, never()).refused(any(), any(), any(), any());
    }

    // SPEC-0025 AC-7
    @Test
    void countsAppliedRefusedFailed() {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-7").resultId("ORD-7").build())
                .thenReturn(ProcessorResult.builder().success(false).duplicate(true).orderId("ORD-7")
                        .errorMessage("Duplicate command C-1").build())
                .thenThrow(new IllegalStateException("database down"));
        when(commandDecoder.decode(eq("commands"), any())).thenThrow(new UndecodableCommandException("not Avro", null));

        commandListener.handle(new org.omslab.common.model.msg.OrderCancelCmd(header("C-1"), "ORD-7", null), Instant.now(), null);
        commandListener.handle(new org.omslab.common.model.msg.OrderCancelCmd(header("C-1"), "ORD-7", null), Instant.now(), null);
        assertThrows(IllegalStateException.class, () -> commandListener.handle(
                new org.omslab.common.model.msg.OrderCancelCmd(header("C-2"), "ORD-7", null), Instant.now(), null));
        assertThrows(IllegalArgumentException.class, () -> commandListener.handle(
                new QuoteCreateCmd(header("c-q"), new org.omslab.common.model.msg.Quote()), Instant.now(), null));
        assertThrows(UndecodableCommandException.class,
                () -> commandListener.consume(new ConsumerRecord<>("commands", 0, 0L, "K", new byte[] {1})));

        assertEquals(1.0, consumed("OrderCancelCmd", "applied"));
        assertEquals(1.0, consumed("OrderCancelCmd", "refused"));
        assertEquals(1.0, consumed("OrderCancelCmd", "failed"));
        assertEquals(1.0, consumed("QuoteCreateCmd", "failed"));
        assertEquals(1.0, consumed("undecodable", "failed"));
    }

    // SPEC-0025 AC-7
    @Test
    void mdcCarriesCommandAndCorrelationId() {
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        Logger logger = (Logger) LoggerFactory.getLogger("org.omslab.core");
        logger.addAppender(logs);
        try {
            when(orderLifecycleCommandProcessor.process(any(), any())).thenAnswer(invocation -> {
                // What a processor logs inside the command's processing carries the ids too.
                assertEquals("c-mdc", MDC.get("commandId"));
                assertEquals("ROOT-1", MDC.get("correlationId"));
                return ProcessorResult.builder().success(true).orderId("ORD-2").resultId("ORD-2").action(LifecycleAction.ACCEPT).build();
            });

            commandListener.handle(new org.omslab.common.model.msg.OrderAcceptCmd(header("c-mdc"), "ORD-2"), Instant.now(), null);
        } finally {
            logger.detachAppender(logs);
        }

        assertEquals(1, logs.list.size(), "one line per command, the dispatcher's (SPEC-0141): " + logs.list);
        for (ILoggingEvent event : logs.list) {
            assertEquals("c-mdc", event.getMDCPropertyMap().get("commandId"), event.getFormattedMessage());
            assertEquals("ROOT-1", event.getMDCPropertyMap().get("correlationId"), event.getFormattedMessage());
        }
        assertNull(MDC.get("commandId"), "cleared after the command");
        assertNull(MDC.get("correlationId"), "cleared after the command");
    }

    private double consumed(String type, String outcome) {
        var counter = meterRegistry.find("oms.commands.consumed").tag("type", type).tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }

    @Test
    void consume_undecodableRecordThrowsWithoutProcessing() {
        byte[] bytes = {42};
        when(commandDecoder.decode("commands", bytes))
                .thenThrow(new UndecodableCommandException("not Avro", new RuntimeException()));

        assertThrows(UndecodableCommandException.class,
                () -> commandListener.consume(new ConsumerRecord<>("commands", 0, 0L, "K", bytes)));

        verify(orderLifecycleCommandProcessor, never()).process(any(), any());
    }

    /** SPEC-0204 AC-8: the schema registry is away. The failure keeps its type, and the attempt is counted. */
    @Test
    void registryOutage_isCountedAndRethrownAsItself() {
        var outage = new org.apache.kafka.common.errors.TimeoutException("registry unavailable");
        when(commandDecoder.decode(any(), any())).thenThrow(outage);

        assertEquals(outage, assertThrows(org.apache.kafka.common.errors.TimeoutException.class,
                () -> commandListener.consume(new ConsumerRecord<>("commands", 0, 0L, "K", new byte[] {1}))));

        assertEquals(1.0, consumed("undecodable", "failed"));
    }

    /** One record of each registered type, its fields set from the setters' types. */
    static Stream<SpecificRecord> registeredRecords() {
        return Stream.of(
                        org.omslab.common.model.msg.OrderCreateCmd.class, org.omslab.common.model.msg.OrderAcceptCmd.class,
                        org.omslab.common.model.msg.ExecutionCreateCmd.class, org.omslab.common.model.msg.OrderRejectCmd.class,
                        org.omslab.common.model.msg.OrderCancelCmd.class, org.omslab.common.model.msg.OrderCancelRequestCmd.class,
                        org.omslab.common.model.msg.OrderCancelRejectCmd.class, org.omslab.common.model.msg.OrderExpireCmd.class,
                        org.omslab.common.model.msg.OrderCloseCmd.class, org.omslab.common.model.msg.OrderPlaceCmd.class,
                        org.omslab.common.model.msg.OrderReplaceRequestCmd.class, org.omslab.common.model.msg.OrderReplaceCmd.class,
                        org.omslab.common.model.msg.ExecutionBustCmd.class, org.omslab.common.model.msg.ExecutionWhackCmd.class,
                        org.omslab.common.model.msg.ExecutionCorrectCmd.class)
                .map(CommandListenerTest::sample);
    }

    private static SpecificRecord sample(Class<? extends SpecificRecord> type) {
        try {
            SpecificRecord record = type.getDeclaredConstructor().newInstance();
            for (org.apache.avro.Schema.Field field : record.getSchema().getFields()) {
                Method setter = setter(type, field.name());
                Class<?> param = setter.getParameterTypes()[0];
                Object value;
                if (field.name().equals("header")) {
                    value = header("C-" + type.getSimpleName());
                } else if (param == String.class || param == CharSequence.class) {
                    value = field.name() + "-" + type.getSimpleName();
                } else if (param == BigDecimal.class) {
                    value = new BigDecimal("12.5");
                } else if (param == Instant.class) {
                    value = SENT_AT;
                } else if (param.isEnum()) {
                    value = param.getEnumConstants()[param.getEnumConstants().length - 1];
                } else {
                    value = param.getDeclaredConstructor().newInstance();
                }
                setter.invoke(record, value);
            }
            return record;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(type.getName(), e);
        }
    }

    private static Method setter(Class<?> type, String field) {
        String name = "set" + Character.toUpperCase(field.charAt(0)) + field.substring(1);
        return Arrays.stream(type.getMethods())
                .filter(m -> m.getName().equals(name) && m.getParameterCount() == 1)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(type.getSimpleName() + " has no " + name));
    }

    private static Object get(Object bean, String field) throws ReflectiveOperationException {
        return bean.getClass().getMethod("get" + Character.toUpperCase(field.charAt(0)) + field.substring(1)).invoke(bean);
    }

    /**
     * SPEC-0106 AC-1: every registered record reaches the dispatcher as the command-API model of the
     * same type, with its fields and its header, and is counted applied or refused under its type.
     */
    @ParameterizedTest
    @MethodSource("registeredRecords")
    void eachRegisteredType_isMappedWithItsHeaderAndCounted(SpecificRecord record) throws ReflectiveOperationException {
        String type = record.getClass().getSimpleName();
        org.omslab.common.model.cmd.Order mappedOrder = new org.omslab.common.model.cmd.Order().clOrdId("C1");
        org.omslab.common.model.cmd.Execution mappedExecution = new org.omslab.common.model.cmd.Execution().execId("E1").orderId("ORD-1");
        lenient().when(orderMapper.toCmdOrder(any(org.omslab.common.model.msg.Order.class))).thenReturn(mappedOrder);
        lenient().when(orderMapper.toCmdExecution(any(org.omslab.common.model.msg.Execution.class))).thenReturn(mappedExecution);
        CommandDispatcher dispatcher = mock(CommandDispatcher.class);
        when(dispatcher.dispatch(any(), any())).thenReturn(
                new CommandDispatch.Applied("ORD-1", "ORD-1", 1L, "applied", false),
                // A repeat, which is acknowledged for every type (SPEC-0135).
                new CommandDispatch.Refused("ORD-1", "no", true, "C-" + type, "no"));
        CommandListener listener = new CommandListener(registry(), commandHeaderMapper, commandDecoder, dispatcher, heldKeys, meterRegistry);

        listener.handle(record, Instant.now(), null);
        listener.handle(record, Instant.now(), null);

        ArgumentCaptor<Command> captor = ArgumentCaptor.forClass(Command.class);
        verify(dispatcher, org.mockito.Mockito.times(2)).dispatch(captor.capture(), argThat(o -> o.source() == CommandSource.KAFKA));
        Command cmd = captor.getValue();
        assertEquals(type, cmd.getClass().getSimpleName());
        assertEquals("org.omslab.common.model.cmd", cmd.getClass().getPackageName());
        assertTrue(hasHeader(cmd, type, "C-" + type), "header of " + type);
        for (org.apache.avro.Schema.Field field : record.getSchema().getFields()) {
            if (field.name().equals("header")) {
                continue;
            }
            Object avro = get(record, field.name());
            Object model = get(cmd, field.name());
            String what = type + "." + field.name();
            switch (avro) {
                case Instant instant -> assertEquals(OffsetDateTime.ofInstant(instant, ZoneOffset.UTC), model, what);
                case Enum<?> e -> assertEquals(e.name(), ((Enum<?>) model).name(), what);
                case org.omslab.common.model.msg.Order o -> assertSame(mappedOrder, model, what);
                case org.omslab.common.model.msg.Execution x -> assertSame(mappedExecution, model, what);
                default -> assertEquals(avro, model, what);
            }
        }
        assertEquals(1.0, consumed(type, "applied"));
        assertEquals(1.0, consumed(type, "refused"));
    }

    /** SPEC-0149 AC-2: a held command leaves the listener, for the error handler, and is counted as held. */
    @Test
    void aHeldCommandIsCountedHeld() {
        when(heldKeys.heldBehind(eq("ORD-7"), any())).thenReturn(java.util.Optional.of(POSITION));

        assertThrows(org.omslab.core.service.command.KeyHeldException.class, () -> commandListener.handle(
                new org.omslab.common.model.msg.OrderCancelCmd(header("C-1"), "ORD-7", null), Instant.now(), null));

        assertEquals(1.0, consumed("OrderCancelCmd", "held"));
        assertEquals(0.0, consumed("OrderCancelCmd", "failed"));
    }

    /** SPEC-0149 AC-10: neither is a dead letter, so neither holds (nor releases) anything. */
    @Test
    void aDuplicateAndAConcurrencyFailureHoldNothing() {
        when(commandDecoder.decode(any(), any()))
                .thenReturn(new org.omslab.common.model.msg.OrderCancelCmd(header("C-1"), "ORD-7", null));
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(false).duplicate(true).orderId("ORD-7")
                        .errorMessage("Duplicate command C-1").build())
                .thenThrow(new org.springframework.dao.OptimisticLockingFailureException("order changed"));
        ConsumerRecord<String, byte[]> record = new ConsumerRecord<>("commands", 2, 7L, "ORD-7", new byte[] {1});

        assertDoesNotThrow(() -> commandListener.consume(record));
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class, () -> commandListener.consume(record));

        verify(heldKeys, never()).hold(any(), any(), any(), any());
        verify(heldKeys, never()).release(any());
    }

    /** SPEC-0149 AC-4: the hold goes when its redriven record was handled, applied or refused, not when it failed. */
    @Test
    void aHandledRedriveReleasesItsHold() {
        when(commandDecoder.decode(any(), any()))
                .thenReturn(new org.omslab.common.model.msg.OrderCancelCmd(header("C-1"), "ORD-7", null));
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenThrow(new IllegalStateException("database down"))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-7").resultId("ORD-7").build());
        ConsumerRecord<String, byte[]> record = new ConsumerRecord<>("commands", 2, 9L, "ORD-7", new byte[] {1});
        record.headers().add(org.omslab.core.service.command.HeldKeys.REDRIVE_HOLD_HEADER, POSITION.toHeader());

        assertThrows(IllegalStateException.class, () -> commandListener.consume(record));
        verify(heldKeys, never()).handled(any());

        commandListener.consume(record);
        verify(heldKeys).handled(argThat(from -> POSITION.equals(from.redriveOf()) && from.position().offset() == 9L));
        verify(heldKeys, org.mockito.Mockito.times(2)).heldBehind(eq("ORD-7"), argThat(origin -> POSITION.equals(origin.kafkaRecord().redriveOf())
                && origin.kafkaRecord().position().offset() == 9L));
    }

    private static final org.omslab.core.service.command.RecordPosition POSITION =
            new org.omslab.core.service.command.RecordPosition("commands", 2, 7L);
}
