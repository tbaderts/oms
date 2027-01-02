package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.omslab.common.model.Execution;
import org.omslab.common.model.OrdType;
import org.omslab.common.model.Order;
import org.omslab.common.model.Side;
import org.omslab.common.model.State;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.core.mapper.AvroPayloadCodec;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.model.OutboxMessage;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.repository.OutboxRepository;
import org.omslab.core.service.ConstraintViolations;
import org.omslab.core.service.OrderReplayService;
import org.omslab.core.service.command.tasks.PersistOrderTask;
import org.omslab.core.service.lifecycle.OrderLifecycleCommandProcessor;
import org.omslab.core.service.execution.ExecutionCommandProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Covers the invariants the event log is supposed to provide but previously did not: that every
 * state-changing path records an event, that the log is sequenced and replayable, that a redelivered
 * fill is rejected, and that a failed pipeline leaves nothing behind.
 */
class EventSourcingIntegrationTest extends AbstractKafkaOffIntegrationTest {

    private static final String ORDER_ID = "ORD-ES-1";

    @Autowired private OrderRepository orderRepository;
    @Autowired private ExecutionRepository executionRepository;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private org.omslab.core.service.OutboxPayloads outboxPayloads;
    @Autowired private OrderLifecycleCommandProcessor orderLifecycleCommandProcessor;
    @Autowired private ExecutionCommandProcessor executionCommandProcessor;
    @Autowired private OrderReplayService orderReplayService;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private AvroPayloadCodec payloadCodec;

    /**
     * SPEC-0020 AC-4. The relay is off in this class (no Kafka), so the staged rows stay: the fill
     * stages its order and execution messages as before, then the OrderExecution as a
     * generic payload that decodes to the record the topic receives.
     */
    @Test
    void fill_stagesOrderExecutionAsGenericPayload() {
        accept();
        TestCommands.applyFill(executionCommandProcessor, execution("EX-G1", "4.0000"));

        List<OutboxMessage> staged = outboxRepository.findAll().stream()
                .sorted(java.util.Comparator.comparing(OutboxMessage::getId))
                .toList();
        assertEquals(
                List.of(OutboxMessage.AggregateType.ORDER, OutboxMessage.AggregateType.ORDER,
                        OutboxMessage.AggregateType.EXECUTION, OutboxMessage.AggregateType.PROJECTION),
                staged.stream().map(OutboxMessage::getAggregateType).toList(),
                "ack, then the fill's order, execution and order-execution messages");

        OutboxMessage projected = staged.getLast();
        assertEquals("org.omslab.common.model.msg.OrderExecution", projected.getPayloadType());
        assertEquals(ORDER_ID, projected.getMessageKey());
        assertEquals(2L, projected.getOrderVersion());
        var record = (org.omslab.common.model.msg.OrderExecution)
                payloadCodec.decode(projected.getPayloadType(), projected.getPayload());
        assertEquals("EX-G1", record.getExecId());
        assertEquals(ORDER_ID, record.getOrderId());
        assertEquals(2L, record.getOrderVersion());
        assertEquals(0, new BigDecimal("4.0000").compareTo(record.getCumQty()));
        assertEquals("ACC-ES", record.getAccount());
    }

    @BeforeEach
    void setUp() {
        outboxRepository.deleteAll();
        orderEventRepository.deleteAll();
        executionRepository.deleteAll();
        orderRepository.deleteAll();

        orderRepository.save(
                Order.builder()
                        .orderId(ORDER_ID)
                        .sessionId("SES-ES-1")
                        .clOrdId("CL-ES-1")
                        .account("ACC-ES")
                        .symbol("AAPL")
                        .ordType(OrdType.LIMIT)
                        .side(Side.BUY)
                        .orderQty(new BigDecimal("10.0000"))
                        .price(new BigDecimal("100.00"))
                        .cumQty(BigDecimal.ZERO)
                        .leavesQty(new BigDecimal("10.0000"))
                        .state(State.UNACK)
                        .build());
    }

    @Test
    void acceptAndFill_appendSequencedEventsAndStageOutboxMessages() {
        accept();

        TestCommands.applyFill(executionCommandProcessor, execution("EX-1", "4.0000"));
        TestCommands.applyFill(executionCommandProcessor, execution("EX-2", "6.0000"));

        List<OrderEvent> history = orderReplayService.history(ORDER_ID);
        assertEquals(
                List.of(Event.ACK, Event.PARTIAL_FILL, Event.FILL),
                history.stream().map(OrderEvent::getEvent).toList(),
                "every state-changing path must record an event");
        assertEquals(List.of(1L, 2L, 3L), history.stream().map(OrderEvent::getVersion).toList());
        assertTrue(orderReplayService.isContiguous(ORDER_ID));

        assertEquals(
                List.of(State.LIVE, State.LIVE, State.FILLED),
                history.stream().map(OrderEvent::getResultingState).toList());

        // One order message per event, plus an execution and an order-execution message per fill
        // (SPEC-0019).
        assertEquals(7, outboxRepository.count());

        // Each staged order message must carry a distinct eventId, otherwise consumers cannot tell
        // two updates apart or spot a redelivery.
        List<Long> orderMessageVersions =
                outboxRepository.findAll().stream()
                        .filter(m -> m.getAggregateType() == OutboxMessage.AggregateType.ORDER)
                        .map(OutboxMessage::getOrderVersion)
                        .sorted()
                        .toList();
        assertEquals(List.of(1L, 2L, 3L), orderMessageVersions);
    }

    @Test
    void replay_reconstructsTheOrderAtEachVersion() {
        accept();
        TestCommands.applyFill(executionCommandProcessor, execution("EX-1", "4.0000"));

        Order atAck = orderReplayService.replayAt(ORDER_ID, 1).orElseThrow();
        assertEquals(State.LIVE, atAck.getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(atAck.getCumQty()));

        Order latest = orderReplayService.replay(ORDER_ID).orElseThrow();
        assertEquals(State.LIVE, latest.getState());
        assertEquals(0, new BigDecimal("4.0000").compareTo(latest.getCumQty()));

        // Replay must agree with the live row, otherwise some path mutated the order silently.
        Order live = orderRepository.findByOrderId(ORDER_ID).orElseThrow();
        assertEquals(live.getState(), latest.getState());
        assertEquals(0, live.getCumQty().compareTo(latest.getCumQty()));
    }

    /**
     * At-least-once delivery means the same fill can arrive twice. Applying it twice would
     * double-count cumQty and could drive the order to FILLED on half its real volume.
     */
    @Test
    void duplicateExecution_isRejectedAndChangesNothing() {
        accept();
        assertTrue(TestCommands.applyFill(executionCommandProcessor, execution("EX-DUP", "4.0000")).isSuccess());

        long eventsBefore = orderEventRepository.count();
        long outboxBefore = outboxRepository.count();

        assertFalse(TestCommands.applyFill(executionCommandProcessor, execution("EX-DUP", "4.0000")).isSuccess());

        assertEquals(1L, executionRepository.count());
        assertEquals(eventsBefore, orderEventRepository.count());
        assertEquals(outboxBefore, outboxRepository.count());

        Order order = orderRepository.findByOrderId(ORDER_ID).orElseThrow();
        assertEquals(0, new BigDecimal("4.0000").compareTo(order.getCumQty()));
    }

    /**
     * SPEC-0046 AC-6: a fill command that the order already applied is refused as a duplicate. With
     * another execId it is a conflict (SPEC-0205). Neither changes anything.
     */
    @Test
    void fillWithRepeatedCommandId_isRefusedAsDuplicate() {
        accept();
        var first = executionCommandProcessor.process(execution("EX-F1", "4.0000"), fillCommand("F-1", "EX-F1"));
        assertTrue(first.isSuccess());
        assertFalse(first.isDuplicate());
        long eventsBefore = orderEventRepository.count();
        long outboxBefore = outboxRepository.count();

        var repeat = executionCommandProcessor.process(execution("EX-F1", "4.0000"), fillCommand("F-1", "EX-F1"));
        var conflict = executionCommandProcessor.process(execution("EX-F2", "4.0000"), fillCommand("F-1", "EX-F2"));

        assertFalse(repeat.isSuccess());
        assertTrue(repeat.isDuplicate(), "refused as a duplicate, not as any other failure");
        assertFalse(conflict.isSuccess());
        assertFalse(conflict.isDuplicate());
        assertEquals("F-1", conflict.getConflict().id());
        assertEquals(1L, executionRepository.count());
        assertEquals(eventsBefore, orderEventRepository.count());
        assertEquals(outboxBefore, outboxRepository.count());
    }

    private static org.omslab.common.model.cmd.ExecutionCreateCmd fillCommand(String commandId, String execId) {
        return new org.omslab.common.model.cmd.ExecutionCreateCmd()
                .type("ExecutionCreateCmd")
                .commandId(commandId)
                .execution(new org.omslab.common.model.cmd.Execution().symbol("AAPL").execId(execId).orderId(ORDER_ID));
    }

    /**
     * The orchestrator turns task failures into results rather than exceptions, so without an
     * explicit rollback the transaction would commit whatever earlier tasks wrote while the caller
     * was told the command failed.
     */
    @Test
    void failedPipeline_leavesNoPartialWrites() {
        accept();

        // Overfilling fails at CalculateOrderQuantitiesTask, after the order was already loaded and
        // before persistence — nothing from this command may survive.
        var result = TestCommands.applyFill(executionCommandProcessor, execution("EX-TOO-BIG", "999.0000"));

        assertFalse(result.isSuccess());
        assertEquals(0L, executionRepository.count());

        Order order = orderRepository.findByOrderId(ORDER_ID).orElseThrow();
        assertEquals(State.LIVE, order.getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(order.getCumQty()));
    }

    /**
     * The relay's claim query is the most critical piece of the outbox and is not exercised by the
     * relay itself here (it is disabled without Kafka), so drive it directly: a pessimistic lock with
     * SKIP_LOCKED plus a Limit parameter is exactly the kind of query that compiles fine and fails at
     * runtime.
     */
    @Test
    void claimPending_returnsMessagesInIdOrderAndRespectsTheLimit() {
        accept();
        TestCommands.applyFill(executionCommandProcessor, execution("EX-C1", "1.0000"));

        transactionTemplate.executeWithoutResult(status -> {
            List<OutboxMessage> all = outboxRepository.claimPending(Limit.of(100));
            // ACK order message, then the fill's order, execution and order-execution messages.
            assertEquals(4, all.size());
            assertEquals(
                    all.stream().map(OutboxMessage::getId).sorted().toList(),
                    all.stream().map(OutboxMessage::getId).toList(),
                    "messages must come back in id order, which is commit order");

            List<OutboxMessage> firstOnly = outboxRepository.claimPending(Limit.of(1));
            assertEquals(1, firstOnly.size());
            assertEquals(all.get(0).getId(), firstOnly.get(0).getId());
        });
    }

    /**
     * A fill must reach downstream complete. The order message previously carried no fill progress
     * at all, so a consumer's live update blanked out the quantities it had loaded from the snapshot
     * API, and the execution message carried nothing but two identifiers.
     */
    @Test
    void stagedMessages_carryTheFillAndTheResultingPosition() {
        accept();
        TestCommands.applyFill(executionCommandProcessor, execution("EX-Q1", "4.0000"));

        // Since SPEC-0047 the rows are pointers: what they carry is the record they resolve to,
        // which is what the relay publishes.
        OutboxMessage orderMessage =
                outboxRepository.findAll().stream()
                        .filter(m -> m.getAggregateType() == OutboxMessage.AggregateType.ORDER)
                        .max(java.util.Comparator.comparing(OutboxMessage::getId))
                        .orElseThrow();
        var order = (org.omslab.common.model.msg.OrderMessage) resolve(orderMessage);
        assertEquals(0, new BigDecimal("4.0000").compareTo(order.getCumQty()));
        assertEquals(0, new BigDecimal("6.0000").compareTo(order.getLeavesQty()));

        OutboxMessage executionMessage =
                outboxRepository.findAll().stream()
                        .filter(m -> m.getAggregateType() == OutboxMessage.AggregateType.EXECUTION)
                        .findFirst()
                        .orElseThrow();
        var staged = (org.omslab.common.model.msg.Execution) resolve(executionMessage);
        assertEquals("EX-Q1", staged.getExecId());
        assertEquals(0, new BigDecimal("4.0000").compareTo(staged.getLastQty()));
        assertEquals(0, new BigDecimal("4.0000").compareTo(staged.getCumQty()));
        assertEquals(0, new BigDecimal("6.0000").compareTo(staged.getLeavesQty()));

        // The persisted execution row carries the resulting position too, the way a FIX
        // ExecutionReport does — so the audit record stands on its own.
        Execution persisted = executionRepository.findAll().get(0);
        assertEquals(0, new BigDecimal("4.0000").compareTo(persisted.getCumQty()));
        assertEquals(0, new BigDecimal("6.0000").compareTo(persisted.getLeavesQty()));
    }

    private Object resolve(OutboxMessage row) {
        var resolution = outboxPayloads.resolve(java.util.List.of(row)).get(row);
        if (resolution.failure() != null) {
            throw resolution.failure();
        }
        return resolution.record();
    }

    /** Parked messages (SPEC-0077: dead-lettered) drop out of the claim set and are counted as stuck. */
    @Test
    void claimPending_skipsParkedMessages() {
        accept();

        Long parkedId = transactionTemplate.execute(status -> {
            OutboxMessage staged = outboxRepository.claimPending(Limit.of(1)).get(0);
            staged.park("orders.oms-core.DLT", "planted", Instant.now());
            return outboxRepository.saveAndFlush(staged).getId();
        });

        transactionTemplate.executeWithoutResult(status -> {
            assertTrue(
                    outboxRepository.claimPending(Limit.of(100)).stream()
                            .noneMatch(m -> m.getId().equals(parkedId)));
            assertEquals(1, outboxRepository.countByParkedAtIsNotNull());
        });
    }

    /** A message waiting out its back-off (SPEC-0077) is not claimed until it is due. */
    @Test
    void claimPending_skipsMessagesWaitingOutTheirBackOff() {
        accept();

        Long waitingId = transactionTemplate.execute(status -> {
            OutboxMessage staged = outboxRepository.claimPending(Limit.of(1)).get(0);
            staged.recordRetryableFailure("planted", Instant.now(), java.time.Duration.ofHours(1));
            return outboxRepository.saveAndFlush(staged).getId();
        });
        transactionTemplate.executeWithoutResult(status -> assertTrue(
                outboxRepository.claimPending(Limit.of(100)).stream().noneMatch(m -> m.getId().equals(waitingId))));

        transactionTemplate.executeWithoutResult(status -> {
            OutboxMessage due = outboxRepository.findById(waitingId).orElseThrow();
            due.recordRetryableFailure("planted", Instant.now().minus(java.time.Duration.ofHours(2)), java.time.Duration.ofHours(1));
            outboxRepository.saveAndFlush(due);
        });
        transactionTemplate.executeWithoutResult(status -> assertTrue(
                outboxRepository.claimPending(Limit.of(100)).stream().anyMatch(m -> m.getId().equals(waitingId)),
                "claimable again once its back-off has passed"));
    }

    /** version is the per-order sequence published to Kafka as eventId; it must actually advance. */
    @Test
    void orderVersionAdvancesOnEveryUpdate() {
        long initial = orderRepository.findByOrderId(ORDER_ID).orElseThrow().getVersion();

        accept();
        long afterAccept = orderRepository.findByOrderId(ORDER_ID).orElseThrow().getVersion();
        assertTrue(afterAccept > initial, "accept must bump the version");

        TestCommands.applyFill(executionCommandProcessor, execution("EX-V", "1.0000"));
        long afterFill = orderRepository.findByOrderId(ORDER_ID).orElseThrow().getVersion();
        assertTrue(afterFill > afterAccept, "fill must bump the version");
    }

    /**
     * SPEC-0134: PersistOrderTask refuses a create as a duplicate only when the violation names the
     * unique (session_id, cl_ord_id). Shown here on PostgreSQL: the insert of a second order with the
     * same pair is recognised by that name, and another violation of the same insert is not, so it
     * stays a fault.
     */
    @Test
    void duplicateSessionAndClOrdId_isRecognisedByItsConstraintName() {
        Order first = orderRepository.findByOrderId(ORDER_ID).orElseThrow();

        DataIntegrityViolationException duplicate = assertThrows(DataIntegrityViolationException.class,
                () -> orderRepository.saveAndFlush(first.toBuilder().id(null).orderId("ORD-ES-2").build()));
        assertTrue(ConstraintViolations.names(duplicate, PersistOrderTask.SESSION_CL_ORD_ID_CONSTRAINT),
                String.valueOf(duplicate.getMostSpecificCause().getMessage()));

        DataIntegrityViolationException tooLong = assertThrows(DataIntegrityViolationException.class,
                () -> orderRepository.saveAndFlush(
                        first.toBuilder().id(null).orderId("ORD-ES-3").clOrdId("C".repeat(300)).build()));
        assertFalse(ConstraintViolations.names(tooLong, PersistOrderTask.SESSION_CL_ORD_ID_CONSTRAINT),
                String.valueOf(tooLong.getMostSpecificCause().getMessage()));
    }

    private void accept() {
        var result =
                orderLifecycleCommandProcessor.process(new OrderAcceptCmd().type("OrderAcceptCmd").commandId(java.util.UUID.randomUUID().toString()).orderId(ORDER_ID), java.time.Instant.now());
        assertTrue(result.isSuccess(), () -> "accept failed: " + result.getErrorMessage());
    }

    private Execution execution(String execId, String lastQty) {
        return Execution.builder()
                .orderId(ORDER_ID)
                .symbol("AAPL")
                .execId(execId)
                .lastQty(new BigDecimal(lastQty))
                .lastPx(new BigDecimal("100.00"))
                .build();
    }
}
