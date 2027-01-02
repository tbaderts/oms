package org.omslab.core.service.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.omslab.common.model.CancelState;
import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.common.model.cmd.OrderCancelCmd;
import org.omslab.common.model.cmd.OrderCancelRejectCmd;
import org.omslab.common.model.cmd.OrderCancelRequestCmd;
import org.omslab.common.model.cmd.OrderCloseCmd;
import org.omslab.common.model.cmd.OrderExpireCmd;
import org.omslab.common.model.cmd.OrderRejectCmd;
import org.omslab.common.orchestration.TaskOrchestrator;
import org.omslab.core.service.ProcessorResult;
import org.omslab.core.model.Event;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.OrderEventAppender;
import org.omslab.core.service.command.tasks.PublishOrderEventTask;
import org.omslab.core.service.lifecycle.tasks.ApplyLifecycleActionTask;
import org.omslab.core.service.lifecycle.tasks.DeduplicateCommandTask;
import org.omslab.core.service.lifecycle.tasks.LoadOrderTask;
import org.omslab.core.service.lifecycle.tasks.SaveOrderTask;
import org.omslab.core.service.lifecycle.tasks.ValidateLifecycleActionTask;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

/**
 * Runs the real pipeline and tasks against a mocked repository and appender, so each rule in the
 * {@link LifecycleAction} table is exercised exactly as production runs it.
 */
@ExtendWith(MockitoExtension.class)
class OrderLifecycleCommandProcessorTest {

    private static final String ORDER_ID = "ORD-1";
    private static final String CLIENT_TEXT = "Sample order";

    @Mock private OrderRepository orderRepository;

    @Mock private OrderEventAppender orderEventAppender;

    @Mock private OrderEventRepository orderEventRepository;

    private OrderLifecycleCommandProcessor processor;

    @BeforeEach
    void setUp() {
        processor =
                new OrderLifecycleCommandProcessor(
                        new TaskOrchestrator(),
                        new LoadOrderTask(new org.omslab.core.service.tree.TreeLock(orderRepository)),
                        new DeduplicateCommandTask(
                                orderEventRepository,
                                new org.omslab.core.service.command.CommandContent(tools.jackson.databind.json.JsonMapper.builder().build()),
                                org.mockito.Mockito.mock(org.omslab.core.repository.ExecutionRepository.class)),
                        new org.omslab.core.service.command.tasks.CheckExpectedOrderVersionTask(),
                        new ValidateLifecycleActionTask(new org.omslab.common.state.OrderStateMachines(), orderRepository),
                        new ApplyLifecycleActionTask(
                                new org.omslab.core.service.sla.OrderSlaRecorder(
                                        new io.micrometer.core.instrument.simple.SimpleMeterRegistry(),
                                        java.time.Clock.systemUTC(),
                                        org.mockito.Mockito.mock(org.omslab.core.service.calendar.VenueResolver.class, invocation -> "XNAS"))),
                        new SaveOrderTask(orderRepository),
                        new PublishOrderEventTask(orderEventAppender),
                        new org.omslab.core.service.tree.RippleToParentTask(
                                orderRepository,
                                orderEventAppender,
                                new org.omslab.common.state.OrderStateMachines(),
                                org.mockito.Mockito.mock(org.omslab.core.service.tree.PendingRequestResolver.class)),
                        new org.omslab.core.service.tree.FanOutToChildrenTask(orderRepository, orderEventAppender));
        lenient()
                .when(orderRepository.saveAndFlush(any(Order.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(orderEventAppender.appendOrderEvent(any(), any(), any())).thenReturn(new AppendedEvent(901L, 1L));
    }

    // ----------------------------------------------------------------------------------------
    // Accept (SPEC-0046: the acknowledgement is a lifecycle action)
    // ----------------------------------------------------------------------------------------

    @Test
    void accept_onUnackOrder_movesToLiveStampsTheMarketAckAndRecordsAck() {
        Instant received = Instant.parse("2026-11-07T09:30:00.240Z");
        givenOrder(order(State.UNACK, null, "100", "0", "100").toBuilder()
                .orderReceivedTime(Instant.parse("2026-11-07T09:30:00.012Z"))
                .build());
        OrderAcceptCmd command = new OrderAcceptCmd().type("OrderAcceptCmd").commandId("CMD-1").orderId(ORDER_ID);

        ProcessorResult result = processor.process(command, received);

        assertTrue(result.isSuccess(), result.getErrorMessage());
        assertEquals(LifecycleAction.ACCEPT, result.getAction());
        assertEquals(ORDER_ID, result.getOrderId());
        assertEquals(ORDER_ID, result.getResultId(), "an order lifecycle command reports the order");
        Order saved = savedOrder();
        assertEquals(State.LIVE, saved.getState());
        assertEquals(received, saved.getMarketAckTime(), "the ack is stamped with the observed ingress time");
        assertEquals(0, new BigDecimal("100").compareTo(saved.getLeavesQty()), "accept closes nothing");
        assertNull(saved.getCancelState());
        verify(orderEventAppender).appendOrderEvent(any(), eq(Event.ACK), eq(command));
    }

    /** Only an UNACK order can be accepted; FILLED → LIVE is reserved for busts (SPEC-0044). */
    @ParameterizedTest
    @EnumSource(value = State.class, names = {"NEW", "LIVE", "FILLED", "CXL", "REJ", "EXP", "CLOSED"})
    void accept_onAnythingButUnack_refused(State state) {
        givenOrder(order(state, null, "100", "0", "100"));

        ProcessorResult result = processor.process(new OrderAcceptCmd().type("OrderAcceptCmd").commandId("CMD-1").orderId(ORDER_ID), Instant.now());

        assertFalse(result.isSuccess());
        verify(orderRepository, never()).saveAndFlush(any());
        verify(orderEventAppender, never()).appendOrderEvent(any(), any(), any());
    }

    @Test
    void accept_repeatedCommandId_refusedAsDuplicate() {
        givenOrder(order(State.UNACK, null, "100", "0", "100"));
        when(orderEventRepository.findCommandJson(ORDER_ID, "A-1"))
                .thenReturn(java.util.Optional.of("{\"type\":\"OrderAcceptCmd\",\"orderId\":\"" + ORDER_ID + "\"}"));

        ProcessorResult result = processor.process(
                new OrderAcceptCmd().type("OrderAcceptCmd").commandId("A-1").orderId(ORDER_ID), Instant.now());

        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("Duplicate command A-1"), result.getErrorMessage());
        verify(orderEventAppender, never()).appendOrderEvent(any(), any(), any());
    }

    // ----------------------------------------------------------------------------------------
    // Effects
    // ----------------------------------------------------------------------------------------

    @Test
    void reject_onUnackOrder_movesToRejWithReasonAndNoOpenQuantity() {
        givenOrder(order(State.UNACK, null, "100", "0", "100"));
        OrderRejectCmd command = new OrderRejectCmd().type("OrderRejectCmd").commandId("CMD-1").orderId(ORDER_ID).text("Unknown symbol ZZZZ");

        ProcessorResult result = processor.process(command, Instant.now());

        assertTrue(result.isSuccess(), result.getErrorMessage());
        Order saved = savedOrder();
        assertEquals(State.REJ, saved.getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(saved.getLeavesQty()));
        assertEquals("Unknown symbol ZZZZ", saved.getRejectReason());
        assertEquals(CLIENT_TEXT, saved.getText(), "the client's text must survive a reject");
        verify(orderEventAppender).appendOrderEvent(any(), eq(Event.REJ), eq(command));
    }

    @Test
    void cancel_onPartiallyFilledLiveOrder_closesOpenQuantityAndKeepsCumQty() {
        givenOrder(order(State.LIVE, CancelState.PCXL, "100", "40", "60"));
        OrderCancelCmd command = new OrderCancelCmd().type("OrderCancelCmd").commandId("CMD-1").orderId(ORDER_ID);

        ProcessorResult result = processor.process(command, Instant.now());

        assertTrue(result.isSuccess(), result.getErrorMessage());
        Order saved = savedOrder();
        assertEquals(State.CXL, saved.getState());
        assertEquals(CancelState.CXL, saved.getCancelState());
        assertEquals(0, BigDecimal.ZERO.compareTo(saved.getLeavesQty()));
        assertEquals(0, new BigDecimal("40").compareTo(saved.getCumQty()));
        verify(orderEventAppender).appendOrderEvent(any(), eq(Event.CXL), eq(command));
    }

    @Test
    void cancelRequest_onLiveOrder_setsPendingCancelAndKeepsState() {
        givenOrder(order(State.LIVE, null, "100", "0", "100"));
        OrderCancelRequestCmd command = new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId(ORDER_ID);

        ProcessorResult result = processor.process(command, Instant.now());

        assertTrue(result.isSuccess(), result.getErrorMessage());
        Order saved = savedOrder();
        assertEquals(State.LIVE, saved.getState());
        assertEquals(CancelState.PCXL, saved.getCancelState());
        assertEquals(0, new BigDecimal("100").compareTo(saved.getLeavesQty()));
        verify(orderEventAppender).appendOrderEvent(any(), eq(Event.CXL_REQUEST), eq(command));
    }

    @Test
    void cancelReject_onPendingCancel_setsCancelStateRejAndKeepsOrderLive() {
        givenOrder(order(State.LIVE, CancelState.PCXL, "100", "0", "100"));
        OrderCancelRejectCmd command =
                new OrderCancelRejectCmd().type("OrderCancelRejectCmd").commandId("CMD-1").orderId(ORDER_ID).text("Unknown order");

        ProcessorResult result = processor.process(command, Instant.now());

        assertTrue(result.isSuccess(), result.getErrorMessage());
        Order saved = savedOrder();
        assertEquals(State.LIVE, saved.getState());
        assertEquals(CancelState.REJ, saved.getCancelState());
        assertEquals(0, new BigDecimal("100").compareTo(saved.getLeavesQty()));
        assertEquals("Unknown order", saved.getRejectReason());
        assertEquals(CLIENT_TEXT, saved.getText());
        verify(orderEventAppender).appendOrderEvent(any(), eq(Event.CXL_REJ), eq(command));
    }

    @Test
    void reject_truncatesReasonToTheColumnWidth() {
        givenOrder(order(State.UNACK, null, "100", "0", "100"));

        processor.process(
                new OrderRejectCmd().type("OrderRejectCmd").commandId("CMD-1").orderId(ORDER_ID).text("A".repeat(255) + "B".repeat(145)), Instant.now());

        Order saved = savedOrder();
        assertEquals(State.REJ, saved.getState());
        assertEquals("A".repeat(255), saved.getRejectReason(), "keeps the first 255 characters");
        assertEquals(CLIENT_TEXT, saved.getText());
    }

    /** A successful cancel is not an error: its reason stays in the event log only. */
    @Test
    void cancel_withReason_doesNotTouchTextOrRejectReason() {
        givenOrder(order(State.LIVE, null, "100", "0", "100"));

        processor.process(
                new OrderCancelCmd().type("OrderCancelCmd").commandId("CMD-1").orderId(ORDER_ID).text("IOC order not marketable"), Instant.now());

        Order saved = savedOrder();
        assertEquals(State.CXL, saved.getState());
        assertEquals(CLIENT_TEXT, saved.getText());
        assertNull(saved.getRejectReason());
    }

    /** The field is the latest refusal: a reject without a reason must not show an older one. */
    @Test
    void reject_withoutText_clearsAnEarlierReason() {
        Order refusedCancel = order(State.LIVE, CancelState.REJ, "100", "0", "100").toBuilder()
                .rejectReason("Too late to cancel")
                .build();
        givenOrder(refusedCancel);

        processor.process(new OrderRejectCmd().type("OrderRejectCmd").commandId("CMD-1").orderId(ORDER_ID), Instant.now());

        Order saved = savedOrder();
        assertEquals(State.REJ, saved.getState());
        assertNull(saved.getRejectReason());
        assertEquals(CLIENT_TEXT, saved.getText());
    }

    /** A pending cancel must not show why an earlier request was refused. */
    @Test
    void cancelRequest_clearsAnEarlierRejectReason() {
        Order refused = order(State.LIVE, CancelState.REJ, "100", "0", "100").toBuilder()
                .rejectReason("Too late to cancel")
                .build();
        givenOrder(refused);

        processor.process(new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId(ORDER_ID), Instant.now());

        Order saved = savedOrder();
        assertEquals(CancelState.PCXL, saved.getCancelState());
        assertNull(saved.getRejectReason());
        assertEquals(CLIENT_TEXT, saved.getText());
    }

    /**
     * SPEC-0094 AC-4: rejectReason is the latest refusal and a new request clears it; the notices
     * keep every refusal, in order.
     */
    @Test
    void cancelRejectsKeepNoticeHistory() {
        java.util.concurrent.atomic.AtomicReference<Order> current =
                new java.util.concurrent.atomic.AtomicReference<>(order(State.LIVE, CancelState.PCXL, "100", "0", "100"));
        when(orderRepository.findRootOrderIdByOrderId(ORDER_ID)).thenReturn(Optional.of(ORDER_ID));
        when(orderRepository.findLockedByOrderId(ORDER_ID)).thenAnswer(call -> Optional.of(current.get()));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(call -> {
            current.set(call.getArgument(0));
            return call.getArgument(0);
        });

        assertTrue(processor.process(new OrderCancelRejectCmd().type("OrderCancelRejectCmd").commandId("CMD-1").orderId(ORDER_ID).text("Too late to cancel"), Instant.now()).isSuccess());
        assertTrue(processor.process(new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId(ORDER_ID), Instant.now()).isSuccess());
        assertNull(current.get().getRejectReason(), "the new request cleared rejectReason");
        assertEquals(1, current.get().getNotices().size(), "but not the notice");
        assertTrue(processor.process(new OrderCancelRejectCmd().type("OrderCancelRejectCmd").commandId("CMD-1").orderId(ORDER_ID).text("Still too late"), Instant.now()).isSuccess());

        Order saved = current.get();
        assertEquals("Still too late", saved.getRejectReason());
        assertEquals(List.of("Too late to cancel", "Still too late"),
                saved.getNotices().stream().map(org.omslab.common.model.OrderNotice::text).toList());
        assertTrue(saved.getNotices().stream().allMatch(n -> n.type().equals("CANCEL_REJECT")
                && n.severity() == org.omslab.common.model.NoticeSeverity.WARNING), saved.getNotices().toString());
        assertEquals(CLIENT_TEXT, saved.getText());
    }

    // ----------------------------------------------------------------------------------------
    // Refusals (AC-9): no save, no event
    // ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"FILLED", "REJ", "CXL"})
    void cancelRequest_onTerminalOrPendingOrder_refused(State state) {
        givenOrder(order(state, null, "100", "100", "0"));
        assertRefused(new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId(ORDER_ID));
    }

    @Test
    void cancelRequest_whenCancelAlreadyPending_refused() {
        givenOrder(order(State.LIVE, CancelState.PCXL, "100", "0", "100"));
        assertRefused(new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId(ORDER_ID));
    }

    @Test
    void cancelRequest_onUnackOrder_refused() {
        givenOrder(order(State.UNACK, null, "100", "0", "100"));
        assertRefused(new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId(ORDER_ID));
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"FILLED", "REJ", "CXL", "CLOSED", "UNACK"})
    void cancel_onTerminal_refused(State state) {
        givenOrder(order(state, null, "100", "100", "0"));
        assertRefused(new OrderCancelCmd().type("OrderCancelCmd").commandId("CMD-1").orderId(ORDER_ID));
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"FILLED", "REJ", "CXL", "CLOSED"})
    void reject_onTerminal_refused(State state) {
        givenOrder(order(state, null, "100", "100", "0"));
        assertRefused(new OrderRejectCmd().type("OrderRejectCmd").commandId("CMD-1").orderId(ORDER_ID));
    }

    // ----------------------------------------------------------------------------------------
    // Expiry and close (SPEC-0029)
    // ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"LIVE", "UNACK"})
    void expire_onOpenOrder_movesToExpClosingOpenQuantityAndKeepingCumQty(State state) {
        givenOrder(order(state, CancelState.PCXL, "100", "40", "60"));
        OrderExpireCmd command = new OrderExpireCmd().type("OrderExpireCmd").commandId("CMD-1").orderId(ORDER_ID).text("Time in force expired");

        ProcessorResult result = processor.process(command, Instant.now());

        assertTrue(result.isSuccess(), result.getErrorMessage());
        Order saved = savedOrder();
        assertEquals(State.EXP, saved.getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(saved.getLeavesQty()));
        assertEquals(0, new BigDecimal("40").compareTo(saved.getCumQty()));
        assertEquals(CancelState.PCXL, saved.getCancelState(), "the cancel state is left as it was");
        assertNull(saved.getRejectReason(), "an expiry is not a refusal");
        verify(orderEventAppender).appendOrderEvent(any(), eq(Event.EXP), eq(command));
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"NEW", "FILLED", "CXL", "REJ", "EXP", "CLOSED"})
    void expire_onFinishedOrNewOrder_refused(State state) {
        givenOrder(order(state, null, "100", "100", "0"));
        assertRefused(new OrderExpireCmd().type("OrderExpireCmd").commandId("CMD-1").orderId(ORDER_ID));
    }

    @Test
    void close_onLiveOrder_closesOpenQuantity() {
        givenOrder(order(State.LIVE, null, "100", "40", "60"));
        OrderCloseCmd command = new OrderCloseCmd().type("OrderCloseCmd").commandId("CMD-1").orderId(ORDER_ID).text("Closed by operations");

        ProcessorResult result = processor.process(command, Instant.now());

        assertTrue(result.isSuccess(), result.getErrorMessage());
        Order saved = savedOrder();
        assertEquals(State.CLOSED, saved.getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(saved.getLeavesQty()));
        assertEquals(0, new BigDecimal("40").compareTo(saved.getCumQty()));
        assertEquals(CLIENT_TEXT, saved.getText(), "the reason stays in the event's command, not on the order");
        verify(orderEventAppender).appendOrderEvent(any(), eq(Event.CLOSE), eq(command));
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"FILLED", "CXL", "REJ", "EXP"})
    void close_onFinishedOrder_keepsQuantities(State state) {
        givenOrder(order(state, null, "100", "40", "0"));
        OrderCloseCmd command = new OrderCloseCmd().type("OrderCloseCmd").commandId("CMD-1").orderId(ORDER_ID).text("End of day");

        ProcessorResult result = processor.process(command, Instant.now());

        assertTrue(result.isSuccess(), result.getErrorMessage());
        Order saved = savedOrder();
        assertEquals(State.CLOSED, saved.getState());
        assertEquals(0, new BigDecimal("40").compareTo(saved.getCumQty()));
        assertEquals(0, BigDecimal.ZERO.compareTo(saved.getLeavesQty()));
        verify(orderEventAppender).appendOrderEvent(any(), eq(Event.CLOSE), eq(command));
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"NEW", "UNACK", "CLOSED"})
    void close_onNewUnackOrClosedOrder_refused(State state) {
        givenOrder(order(state, null, "100", "0", "100"));
        assertRefused(new OrderCloseCmd().type("OrderCloseCmd").commandId("CMD-1").orderId(ORDER_ID));
    }

    // Review: a pending cancel survives expiry and close; a CLOSED order still takes no cancel reject.
    @Test
    void cancelReject_onClosedOrderWithPendingCancel_refused() {
        givenOrder(order(State.CLOSED, CancelState.PCXL, "100", "40", "0"));
        assertRefused(new OrderCancelRejectCmd().type("OrderCancelRejectCmd").commandId("CMD-1").orderId(ORDER_ID).text("Too late"));
    }

    @Test
    void cancelReject_onExpiredOrderWithPendingCancel_isStillRecorded() {
        givenOrder(order(State.EXP, CancelState.PCXL, "100", "40", "0"));
        OrderCancelRejectCmd command = new OrderCancelRejectCmd().type("OrderCancelRejectCmd").commandId("CMD-1").orderId(ORDER_ID).text("Too late");

        assertTrue(processor.process(command, Instant.now()).isSuccess());
        assertEquals(CancelState.REJ, savedOrder().getCancelState());
        assertEquals(State.EXP, savedOrder().getState());
    }

    @Test
    void cancelReject_withoutPendingCancel_refused() {
        givenOrder(order(State.LIVE, null, "100", "0", "100"));
        assertRefused(new OrderCancelRejectCmd().type("OrderCancelRejectCmd").commandId("CMD-1").orderId(ORDER_ID));
    }

    @Test
    void cancelReject_afterAnEarlierCancelReject_refused() {
        givenOrder(order(State.LIVE, CancelState.REJ, "100", "0", "100"));
        assertRefused(new OrderCancelRejectCmd().type("OrderCancelRejectCmd").commandId("CMD-1").orderId(ORDER_ID));
    }

    @Test
    void unknownOrder_refused() {
        when(orderRepository.findRootOrderIdByOrderId(ORDER_ID)).thenReturn(Optional.empty());

        ProcessorResult result =
                processor.process(new OrderCancelCmd().type("OrderCancelCmd").commandId("CMD-1").orderId(ORDER_ID), Instant.now());

        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("Order not found"), result.getErrorMessage());
        verifyNothingWritten();
    }

    @Test
    void blankOrderId_refused() {
        ProcessorResult result =
                processor.process(new OrderRejectCmd().type("OrderRejectCmd").commandId("CMD-1").orderId(""), Instant.now());

        assertFalse(result.isSuccess());
        assertEquals("orderId is required", result.getErrorMessage());
        verifyNothingWritten();
    }

    @Test
    void unsupportedCommand_isAProgrammingError() {
        // A create is not a lifecycle command; accept is one since SPEC-0046.
        Command command = new org.omslab.common.model.cmd.OrderCreateCmd().type("OrderCreateCmd");
        assertThrows(IllegalArgumentException.class, () -> processor.process(command, Instant.now()));
    }

    // ----------------------------------------------------------------------------------------
    // Replay (P-08, AC-10): state preconditions alone are not enough
    // ----------------------------------------------------------------------------------------

    /**
     * After a cancel reject the order is LIVE/REJ, so a replayed cancel request satisfies the
     * state precondition again. Only its commandId tells it apart from a genuinely new request.
     */
    @Test
    void duplicateCommandId_refusedWithoutWrites() {
        givenOrder(order(State.LIVE, CancelState.REJ, "100", "0", "100"));
        when(orderEventRepository.findCommandJson(ORDER_ID, "CR-1"))
                .thenReturn(java.util.Optional.of("{\"type\":\"OrderCancelRequestCmd\",\"orderId\":\"" + ORDER_ID + "\"}"));

        ProcessorResult result =
                processor.process(
                        new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CR-1").orderId(ORDER_ID),
                        Instant.now());

        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("Duplicate command CR-1"), result.getErrorMessage());
        verifyNothingWritten();
    }

    /** SPEC-0205 AC-5: the order applied the id with another command, so this one is refused, and not as a repeat. */
    @Test
    void usedCommandIdOfAnotherCommand_isAConflict() {
        givenOrder(order(State.LIVE, CancelState.REJ, "100", "0", "100"));
        when(orderEventRepository.findCommandJson(ORDER_ID, "CR-1"))
                .thenReturn(java.util.Optional.of("{\"type\":\"OrderAcceptCmd\",\"orderId\":\"" + ORDER_ID + "\"}"));

        ProcessorResult result =
                processor.process(
                        new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CR-1").orderId(ORDER_ID),
                        Instant.now());

        assertFalse(result.isSuccess());
        assertFalse(result.isDuplicate());
        assertEquals("CR-1", result.getConflict().id());
        assertEquals("commandId CR-1 was already applied to order " + ORDER_ID
                + " with other content: type OrderAcceptCmd -> OrderCancelRequestCmd", result.getErrorMessage());
        verifyNothingWritten();
    }

    @Test
    void newCommandId_isApplied() {
        givenOrder(order(State.LIVE, CancelState.REJ, "100", "0", "100"));
        when(orderEventRepository.findCommandJson(ORDER_ID, "CR-2")).thenReturn(java.util.Optional.empty());

        ProcessorResult result =
                processor.process(
                        new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CR-2").orderId(ORDER_ID),
                        Instant.now());

        assertTrue(result.isSuccess(), result.getErrorMessage());
        assertEquals(CancelState.PCXL, savedOrder().getCancelState());
    }

    @Test
    void commandWithoutId_skipsTheLookup() {
        givenOrder(order(State.LIVE, null, "100", "0", "100"));

        assertTrue(processor.process(new OrderCancelCmd().type("OrderCancelCmd").orderId(ORDER_ID), Instant.now()).isSuccess());
        verify(orderEventRepository, never()).findCommandJson(any(), any());
    }

    // ----------------------------------------------------------------------------------------
    // Concurrency (P-08): a version conflict must surface, not become a silent refusal
    // ----------------------------------------------------------------------------------------

    @Test
    void optimisticLockConflict_isRethrownSoTheCallerCanRetry() {
        givenOrder(order(State.LIVE, null, "100", "0", "100"));
        when(orderRepository.saveAndFlush(any(Order.class)))
                .thenThrow(new ObjectOptimisticLockingFailureException(Order.class, 1L));

        assertThrows(
                ObjectOptimisticLockingFailureException.class,
                () -> processor.process(new OrderCancelCmd().type("OrderCancelCmd").commandId("CMD-1").orderId(ORDER_ID), Instant.now()));
        verify(orderEventAppender, never()).appendOrderEvent(any(), any(), any());
    }

    // ----------------------------------------------------------------------------------------

    private void assertRefused(Command command) {
        ProcessorResult result = processor.process(command, Instant.now());

        assertFalse(result.isSuccess(), "expected refusal for " + command);
        assertTrue(result.getErrorMessage().contains("not allowed"), result.getErrorMessage());
        verifyNothingWritten();
    }

    private void verifyNothingWritten() {
        verify(orderRepository, never()).saveAndFlush(any());
        verify(orderRepository, never()).save(any());
        verify(orderEventAppender, never()).appendOrderEvent(any(), any(), any());
    }

    private void givenOrder(Order order) {
        when(orderRepository.findRootOrderIdByOrderId(ORDER_ID)).thenReturn(Optional.of(ORDER_ID));
        when(orderRepository.findLockedByOrderId(ORDER_ID)).thenReturn(Optional.of(order));
    }

    private Order savedOrder() {
        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).saveAndFlush(captor.capture());
        return captor.getValue();
    }

    private static Order order(
            State state, CancelState cancelState, String qty, String cum, String leaves) {
        Order order =
                Order.builder()
                        .id(1L)
                        .orderId(ORDER_ID)
                        .state(state)
                        .cancelState(cancelState)
                        .orderQty(new BigDecimal(qty))
                        .cumQty(new BigDecimal(cum))
                        .leavesQty(new BigDecimal(leaves))
                        .text(CLIENT_TEXT)
                        .build();
        assertNull(order.getRejectReason());
        return order;
    }
}
