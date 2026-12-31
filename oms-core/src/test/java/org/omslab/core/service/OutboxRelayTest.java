package org.omslab.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.omslab.common.model.Order;
import org.omslab.kafka.errors.ErrorPolicyProperties;
import org.omslab.core.mapper.AvroPayloadCodec;
import org.omslab.core.mapper.OutboxRecordMapper;
import org.omslab.core.model.OutboxMessage;
import org.omslab.core.repository.OutboxRepository;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.leadership.Role;
import org.omslab.core.service.sla.OrderSlaRecorder;
import org.omslab.common.model.msg.OrderMessage;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionOperations;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * The relay publishes every aggregate's rows in id order, one after another, while the aggregates
 * proceed in parallel, and a failure holds back only its own aggregate (SPEC-0026).
 */
@ExtendWith(MockitoExtension.class)
class OutboxRelayTest {

    private static final int MAX_ATTEMPTS = 3;

    /** Resolves every row to itself: the fake publisher records rows, not records (SPEC-0047). */
    private static final OutboxPayloads PASS_THROUGH = new OutboxPayloads(null, null, null, null, null, null) {
        @Override
        public Map<OutboxMessage, Resolution> resolve(List<OutboxMessage> rows) {
            Map<OutboxMessage, Resolution> resolved = new java.util.HashMap<>();
            rows.forEach(row -> resolved.put(row, Resolution.of(row)));
            return resolved;
        }
    };

    @Mock private OutboxRepository outboxRepository;
    @Mock private Leadership leadership;
    @Mock private OutboxDeadLetterPublisher deadLetterPublisher;

    /** The error policy (SPEC-0077): a 2-minute window, back-off from 500 ms. */
    private static final ErrorPolicyProperties POLICY =
            new ErrorPolicyProperties("oms-core", Duration.ofMinutes(2), Duration.ofMillis(500), Duration.ofSeconds(30), 2.0);

    private final FakePublisher publisher = new FakePublisher();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    /** The broker acknowledges at NOW; the SPEC-0139 rows were created a known time before. */
    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
    private final java.time.Clock clock = java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC);
    private final OrderSlaRecorder slaRecorder = new OrderSlaRecorder(meterRegistry, clock,
            org.mockito.Mockito.mock(org.omslab.core.service.calendar.VenueResolver.class, invocation -> "XNAS"));
    private OutboxRelay relay;

    @BeforeEach
    void setUp() {
        lenient().when(deadLetterPublisher.deadLetter(any(), any(), any()))
                .thenAnswer(inv -> new OutboxDeadLetterPublisher.Outcome.DeadLettered(
                        inv.<OutboxMessage>getArgument(0).getTopic() + ".oms-core.DLT"));
        relay = new OutboxRelay(outboxRepository, publisher, PASS_THROUGH, meterRegistry, leadership, TransactionOperations.withoutTransaction(), POLICY, deadLetterPublisher, 100, MAX_ATTEMPTS, 5_000, clock, slaRecorder);
    }

    /** The ids of each delete statement, in order; {@link #onDelete} runs during each. */
    private final List<List<Long>> deletes = java.util.Collections.synchronizedList(new ArrayList<>());
    private Runnable onDelete = () -> {};

    @BeforeEach
    void recordDeletes() {
        lenient().doAnswer(inv -> {
            List<Long> ids = new ArrayList<>();
            inv.<Iterable<Long>>getArgument(0).forEach(ids::add);
            deletes.add(ids);
            onDelete.run();
            return null;
        }).when(outboxRepository).deleteAllByIdInBatch(any());
    }

    private void assertDeleted(OutboxMessage row) {
        assertEquals(1, deletes.stream().flatMap(List::stream).filter(row.getId()::equals).count(), "deletes of row " + row.getId());
    }

    private void assertKept(OutboxMessage row) {
        assertTrue(deletes.stream().noneMatch(ids -> ids.contains(row.getId())), "row " + row.getId() + " is kept");
    }

    @AfterEach
    void tearDown() {
        relay.shutdown();
        publisher.scheduler.shutdownNow();
    }

    @Test
    void drain_publishesAndRemovesEachMessage() {
        OutboxMessage first = message(1L, "A");
        OutboxMessage second = message(2L, "B");
        claim(first, second);

        relay.drainBatch();

        assertEquals(List.of(1L, 2L), publisher.sentIds().stream().sorted().toList());
        assertDeleted(first);
        assertDeleted(second);
    }

    /**
     * A failed send must leave the row in place — losing it is exactly the failure mode the relay
     * exists to prevent.
     */
    @Test
    void drain_whenPublishFails_keepsTheMessageAndCountsTheAttempt() {
        OutboxMessage message = message(1L, "A");
        claim(message);
        publisher.answer = m -> failed("broker down");

        relay.drainBatch();

        assertKept(message);
        assertEquals(1, message.getAttempts());
        assertEquals("broker down", message.getLastError());
    }

    // --- SPEC-0139: dwell and processing time ---------------------------------------------------

    /** AC-4: each acknowledged row records its dwell under its topic, from created_at to the broker's ack. */
    @Test
    void dwellIsRecordedPerTopicFromCreatedAtToAck() {
        claim(createdBefore(1L, "A", "oms_orders", 1_000), createdBefore(2L, "B", "oms_orders", 500),
                createdBefore(3L, "C", "oms_executions", 2_000));

        relay.drainBatch();

        assertEquals(2, dwell("oms_orders").count());
        assertEquals(1_500.0, dwell("oms_orders").totalTime(TimeUnit.MILLISECONDS), 0.001);
        assertEquals(1, dwell("oms_executions").count());
        assertEquals(2_000.0, dwell("oms_executions").totalTime(TimeUnit.MILLISECONDS), 0.001);
    }

    /**
     * AC-4 (SPEC-0139 review): an acknowledgement that lands after the drain stopped waiting, while
     * the drain is deleting, is neither deleted nor recorded in this drain. The row is sent again and
     * recorded once, with its delete.
     */
    @Test
    void lateAckAfterTimeoutIsNeitherDeletedNorRecorded() {
        relay.shutdown();
        relay = new OutboxRelay(outboxRepository, publisher, PASS_THROUGH, meterRegistry, leadership, TransactionOperations.withoutTransaction(), POLICY, deadLetterPublisher, 100, MAX_ATTEMPTS, 300, clock, slaRecorder);
        OutboxMessage late = createdBefore(1L, "B", "oms_orders", 1_000);
        OutboxMessage prompt = createdBefore(2L, "A", "oms_orders", 1_000);
        claim(late, prompt);
        CompletableFuture<SendResult<String, Object>> lateAck = new CompletableFuture<>();
        publisher.answer = m -> m == late ? lateAck : acked(m);
        onDelete = () -> lateAck.complete(null);

        relay.drainBatch();

        assertDeleted(prompt);
        assertKept(late);
        assertEquals(1, dwell("oms_orders").count(), "only the deleted row is recorded");
    }

    /** AC-4: a row whose send failed is not published and records no dwell. */
    @Test
    void failedRowRecordsNoDwell() {
        claim(createdBefore(1L, "A", "oms_orders", 1_000));
        publisher.answer = m -> failed("broker down");

        relay.drainBatch();

        assertEquals(null, meterRegistry.find(OutboxRelay.DWELL).timer());
    }

    /** AC-4 (D3): a drain whose transaction rolls back records nothing; a committed one records at commit. */
    @Test
    void rolledBackDrainRecordsNothing() {
        claim(createdBefore(1L, "A", "oms_orders", 1_000));
        TransactionSynchronizationManager.initSynchronization();
        try {
            relay.drainBatch();
            assertEquals(null, meterRegistry.find(OutboxRelay.DWELL).timer(), "nothing before the commit");
            TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            assertEquals(null, meterRegistry.find(OutboxRelay.DWELL).timer(), "nothing after a rollback");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        claim(createdBefore(2L, "A", "oms_orders", 1_000));
        TransactionSynchronizationManager.initSynchronization();
        try {
            relay.drainBatch();
            TransactionSynchronizationUtils.triggerAfterCommit();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertEquals(1, dwell("oms_orders").count(), "recorded once its drain committed");
    }

    /** AC-3: the ack of the row that publishes a market order's creation ends its processing time. */
    @Test
    void processingTimeRunsToTheAckOfTheCreation() {
        OutboxMessage creation = message(1L, "ORD-1");
        relay = relayResolving(Map.of(creation, orderMessage(1L, "MKT", NOW.minusMillis(1_500))));
        claim(creation);

        relay.drainBatch();

        var timer = meterRegistry.find(OrderSlaRecorder.OMS_PROCESSING_TIME).tag("leg", "MKT").tag("venue", "XNAS").timer();
        assertEquals(1, timer.count());
        assertEquals(1_500.0, timer.totalTime(TimeUnit.MILLISECONDS), 0.001);
    }

    /** AC-3: a client order is never released, and a later change of a market order is not its creation. */
    @Test
    void clientOrderAndLaterEventsRecordNoProcessingTime() {
        OutboxMessage client = message(1L, "ORD-CLI");
        OutboxMessage later = message(2L, "ORD-MKT");
        relay = relayResolving(Map.of(client, orderMessage(1L, "CLI", NOW.minusSeconds(1)),
                later, orderMessage(2L, "MKT", NOW.minusSeconds(1))));
        claim(client, later);

        relay.drainBatch();

        assertEquals(2, publisher.sentIds().size());
        assertEquals(null, meterRegistry.find(OrderSlaRecorder.OMS_PROCESSING_TIME).timer());
    }

    private io.micrometer.core.instrument.Timer dwell(String topic) {
        return meterRegistry.get(OutboxRelay.DWELL).tag("topic", topic).timer();
    }

    /** A row on {@code topic} created {@code millis} before the broker's ack at NOW. */
    private static OutboxMessage createdBefore(long id, String aggregate, String topic, long millis) {
        return OutboxMessage.builder()
                .id(id)
                .aggregateType(OutboxMessage.AggregateType.ORDER)
                .messageKey(aggregate)
                .topic(topic)
                .orderPayload(Order.builder().orderId(aggregate).build())
                .createdAt(NOW.minusMillis(millis))
                .attempts(0)
                .build();
    }

    private static OrderMessage orderMessage(long version, String leg, Instant received) {
        OrderMessage message = new OrderMessage();
        message.setEventId(900 + version);
        message.setVersion(version);
        message.setLeg(leg);
        message.setExDestination("XNAS");
        message.setOrderReceivedTime(received);
        return message;
    }

    /** A relay whose rows resolve to the given records (the rest to themselves). */
    private OutboxRelay relayResolving(Map<OutboxMessage, Object> recordsByRow) {
        relay.shutdown();
        OutboxPayloads payloads = new OutboxPayloads(null, null, null, null, null, null) {
            @Override
            public Map<OutboxMessage, Resolution> resolve(List<OutboxMessage> rows) {
                Map<OutboxMessage, Resolution> resolved = new java.util.HashMap<>();
                rows.forEach(row -> resolved.put(row, Resolution.of(recordsByRow.getOrDefault(row, row))));
                return resolved;
            }
        };
        return new OutboxRelay(outboxRepository, publisher, payloads, meterRegistry, leadership,
                TransactionOperations.withoutTransaction(), POLICY, deadLetterPublisher, 100, MAX_ATTEMPTS, 5_000, clock, slaRecorder);
    }

    @Test
    void drain_whenNothingPending_doesNothing() {
        when(outboxRepository.claimPending(any())).thenReturn(List.of());

        relay.drainBatch();

        assertTrue(publisher.sentIds().isEmpty());
    }

    /** SPEC-0142 AC-6: one delete with exactly the acknowledged rows; the failed row stays, charged one attempt. */
    @Test
    void acknowledgedRowsAreDeletedTogetherAndAFailedRowKeepsItsRow() {
        OutboxMessage a = message(1L, "A");
        OutboxMessage b = message(2L, "B");
        OutboxMessage c = message(3L, "C");
        claim(a, b, c);
        publisher.answer = m -> m == b ? failed("poison") : acked(m);

        relay.drainBatch();

        assertEquals(1, deletes.size(), "one delete: " + deletes);
        assertEquals(List.of(1L, 3L), deletes.getFirst().stream().sorted().toList());
        assertEquals(1, b.getAttempts());
        assertEquals("poison", b.getLastError());
    }

    /** SPEC-0142: a batch without an acknowledged row deletes nothing. */
    @Test
    void nothingAcknowledgedDeletesNothing() {
        claim(message(1L, "A"));
        publisher.answer = m -> failed("poison");

        relay.drainBatch();

        assertEquals(List.of(), deletes);
    }

    /** SPEC-0142 AC-7: in a batch of several keys, version 5 of a key is sent only after version 4's ack. */
    @Test
    void aKeysVersionsAreSentInOrderInAMixedBatch() throws Exception {
        OutboxMessage version4 = message(2L, "A");
        OutboxMessage version5 = message(4L, "A");
        claim(message(1L, "B"), version4, message(3L, "C"), version5, message(5L, "B"));
        CompletableFuture<SendResult<String, Object>> ack = new CompletableFuture<>();
        publisher.answer = m -> m == version4 ? ack : acked(m);

        Thread drain = Thread.ofPlatform().start(relay::drainBatch);
        await(() -> publisher.sentIds().containsAll(List.of(1L, 2L, 3L, 5L)), "the other keys and version 4 sent");
        assertFalse(publisher.sentIds().contains(4L), "version 5 waits for version 4's acknowledgement");
        ack.complete(null);
        drain.join(5_000);

        assertEquals(4L, publisher.sentIds().getLast());
        assertDeleted(version4);
        assertDeleted(version5);
    }

    // AC-1
    @Test
    void failureHoldsOnlyItsAggregate() {
        OutboxMessage a1 = message(1L, "A");
        OutboxMessage b1 = message(2L, "B");
        OutboxMessage a2 = message(3L, "A");
        OutboxMessage b2 = message(4L, "B");
        claim(a1, b1, a2, b2);
        publisher.answer = m -> m == a1 ? failed("poison") : acked(m);

        relay.drainBatch();

        assertEquals(List.of(1L, 2L, 4L), publisher.sentIds().stream().sorted().toList(), "A2 is never sent");
        assertDeleted(b1);
        assertDeleted(b2);
        assertKept(a1);
        assertKept(a2);
        assertEquals(1, a1.getAttempts());
        assertEquals("poison", a1.getLastError());
        assertEquals(0, a2.getAttempts(), "A2 was not attempted");
    }

    // AC-2: the same key on another topic is another aggregate; on the same topic, A2 waits for A1's ack.
    @Test
    void rowsOfOneAggregateAreSentInIdOrderAfterEachAck() throws Exception {
        OutboxMessage a1 = message(1L, "A");
        OutboxMessage a2 = message(2L, "A");
        claim(a1, a2);
        Map<Long, CompletableFuture<SendResult<String, Object>>> pending = new ConcurrentHashMap<>();
        publisher.answer = m -> pending.computeIfAbsent(m.getId(), id -> new CompletableFuture<>());

        Thread drain = Thread.ofPlatform().start(relay::drainBatch);
        await(() -> pending.containsKey(1L), "A1 sent");
        Thread.sleep(200);
        assertFalse(pending.containsKey(2L), "A2 must wait for A1's acknowledgement");

        pending.get(1L).complete(null);
        await(() -> pending.containsKey(2L), "A2 sent after A1's ack");
        pending.get(2L).complete(null);
        drain.join(5_000);

        assertEquals(List.of(1L, 2L), publisher.sentIds());
        assertDeleted(a1);
        assertDeleted(a2);
    }

    // AC-2: a failure raised while sending (mapping, serialization) stops the aggregate.
    @Test
    void synchronousFailureStopsTheAggregate() {
        OutboxMessage a1 = message(1L, "A");
        OutboxMessage a2 = message(2L, "A");
        claim(a1, a2);
        publisher.answer = m -> {
            if (m == a1) {
                throw new IllegalStateException("no payload");
            }
            return acked(m);
        };

        relay.drainBatch();

        assertEquals(List.of(1L), publisher.sentIds());
        assertKept(a2);
        assertEquals(1, a1.getAttempts());
        assertEquals("no payload", a1.getLastError());
    }

    // AC-2: a failure reported by the broker after the send stops the aggregate too.
    @Test
    void asynchronousFailureStopsTheAggregate() {
        OutboxMessage a1 = message(1L, "A");
        OutboxMessage a2 = message(2L, "A");
        claim(a1, a2);
        publisher.answer = m -> m == a1 ? later(failed("not leader")) : acked(m);

        relay.drainBatch();

        assertEquals(List.of(1L), publisher.sentIds());
        assertKept(a1);
        assertKept(a2);
        assertEquals(1, a1.getAttempts());
    }

    // AC-2, review: when the drain stops waiting, an unfinished row is neither deleted nor charged
    // (a broker outage must not spend attempt budgets), and nothing behind it is sent.
    @Test
    void timeoutLeavesUnfinishedRowsUntouched() {
        relay.shutdown();
        relay = new OutboxRelay(outboxRepository, publisher, PASS_THROUGH, meterRegistry, leadership, TransactionOperations.withoutTransaction(), POLICY, deadLetterPublisher, 100, MAX_ATTEMPTS, 300, clock, slaRecorder);
        OutboxMessage a1 = message(1L, "A");
        OutboxMessage b1 = message(2L, "B");
        OutboxMessage a2 = message(3L, "A");
        claim(a1, b1, a2);
        publisher.answer = m -> m == a1 ? new CompletableFuture<>() : acked(m);

        relay.drainBatch();

        assertEquals(List.of(1L, 2L), publisher.sentIds().stream().sorted().toList(), "A2 waits behind A1");
        assertDeleted(b1);
        assertKept(a1);
        assertKept(a2);
        assertEquals(0, a1.getAttempts(), "an unanswered send is not a failure");
        assertEquals(0, a2.getAttempts());
    }

    // AC-2, review: an acknowledgement after the drain gave up neither sends the next row nor
    // touches the entities; the row is resent, in order, by the next drain.
    @Test
    void lateAcknowledgementAfterTheDrainChangesNothing() throws Exception {
        relay.shutdown();
        relay = new OutboxRelay(outboxRepository, publisher, PASS_THROUGH, meterRegistry, leadership, TransactionOperations.withoutTransaction(), POLICY, deadLetterPublisher, 100, MAX_ATTEMPTS, 300, clock, slaRecorder);
        OutboxMessage a1 = message(1L, "A");
        OutboxMessage a2 = message(2L, "A");
        claim(a1, a2);
        CompletableFuture<SendResult<String, Object>> late = new CompletableFuture<>();
        publisher.answer = m -> m == a1 ? late : acked(m);

        relay.drainBatch();
        late.complete(null);
        Thread.sleep(300);

        assertEquals(List.of(1L), publisher.sentIds(), "A2 is not sent after the drain stopped waiting");
        assertKept(a1);
        assertEquals(0, a1.getAttempts());
    }

    // AC-2: the aggregate is topic and key; a failure on one topic does not hold the same key on another.
    @Test
    void sameKeyOnAnotherTopicIsAnotherAggregate() {
        OutboxMessage orders1 = message(1L, "A");
        OutboxMessage executions1 = message(2L, "A", "oms_executions");
        OutboxMessage orders2 = message(3L, "A");
        claim(orders1, executions1, orders2);
        publisher.answer = m -> m == orders1 ? failed("poison") : acked(m);

        relay.drainBatch();

        assertEquals(List.of(1L, 2L), publisher.sentIds().stream().sorted().toList());
        assertDeleted(executions1);
        assertKept(orders2);
    }

    // Second review: a broker that cannot be reached (here: no topic metadata within max.block.ms)
    // is retriable. It stops the aggregate and is recorded, but costs no attempt.
    @Test
    void retriableFailureCostsNoAttempt() {
        OutboxMessage a1 = message(1L, "A");
        OutboxMessage a2 = message(2L, "A");
        claim(a1, a2);
        publisher.answer = m -> CompletableFuture.failedFuture(
                new org.apache.kafka.common.errors.TimeoutException("Topic oms_orders not present in metadata after 10000 ms."));

        relay.drainBatch();

        assertEquals(List.of(1L), publisher.sentIds(), "A2 waits behind A1");
        assertKept(a1);
        assertEquals(0, a1.getAttempts(), "an unreachable broker costs no attempt");
        assertTrue(a1.getLastError().contains("not present in metadata"), a1.getLastError());
    }

    // Second review: the schema registry unreachable from the serializer is transient too.
    @Test
    void unreachableRegistryCostsNoAttempt() {
        OutboxMessage a1 = message(1L, "A");
        claim(a1);
        publisher.answer = m -> {
            throw new org.apache.kafka.common.errors.SerializationException(
                    "Error serializing Avro message", new java.io.IOException("Connection refused"));
        };

        relay.drainBatch();

        assertEquals(0, a1.getAttempts());
        assertEquals("Error serializing Avro message", a1.getLastError());
    }

    // Second review: while a send of an aggregate from an earlier drain has not settled, later
    // drains leave the aggregate alone, so a resend can never land after a newer record.
    @Test
    void aggregateWithASendStillInFlightIsSkipped() {
        relay.shutdown();
        relay = new OutboxRelay(outboxRepository, publisher, PASS_THROUGH, meterRegistry, leadership, TransactionOperations.withoutTransaction(), POLICY, deadLetterPublisher, 100, MAX_ATTEMPTS, 300, clock, slaRecorder);
        OutboxMessage a1 = message(1L, "A");
        OutboxMessage b1 = message(2L, "B");
        claim(a1, b1);
        CompletableFuture<SendResult<String, Object>> stillInFlight = new CompletableFuture<>();
        AtomicInteger a1Sends = new AtomicInteger();
        publisher.answer = m -> m == a1 && a1Sends.getAndIncrement() == 0 ? stillInFlight : acked(m);

        relay.drainBatch();
        relay.drainBatch();
        assertEquals(1, a1Sends.get(), "A1 is not sent again while its first send is in flight");

        stillInFlight.complete(null);
        relay.drainBatch();
        assertEquals(2, a1Sends.get(), "after the first send settled, A1 is resent, in order");
        assertDeleted(a1);
        assertEquals(0, a1.getAttempts());
    }

    @Test
    void failureWithoutMessageRecordsItsType() {
        OutboxMessage a1 = message(1L, "A");
        claim(a1);
        publisher.answer = m -> CompletableFuture.failedFuture(new NullPointerException());

        relay.drainBatch();

        assertEquals(1, a1.getAttempts());
        assertTrue(a1.getLastError() != null && a1.getLastError().contains("NullPointerException"), a1.getLastError());
    }

    // SPEC-0077 AC-7: a failure that cannot succeed on a retry is dead-lettered and parked at once.
    @Test
    void nonRetryableFailureIsDeadLetteredAndParked() {
        OutboxMessage a1 = message(1L, "A");
        OutboxMessage a2 = message(2L, "A");
        claim(a1, a2);
        publisher.answer = m -> m == a1 ? CompletableFuture.failedFuture(new NullPointerException("payload")) : acked(m);

        relay.drainBatch();

        verify(deadLetterPublisher, times(1)).deadLetter(org.mockito.ArgumentMatchers.eq(a1), any(), any());
        assertTrue(a1.isParked());
        assertEquals(a1.getTopic() + ".oms-core.DLT", a1.getDeadLetterTopic());
        assertKept(a1);
        assertKept(a2);
        assertEquals(List.of(1L), publisher.sentIds(), "the row behind it is not sent in this drain");
    }

    // SPEC-0077 AC-6: a retryable failure backs off and stays pending within the window.
    @Test
    void retryableFailureBacksOffWithinTheWindow() {
        OutboxMessage a1 = message(1L, "A");
        claim(a1);
        publisher.answer = m -> failed("database unavailable");
        Instant before = Instant.now();

        relay.drainBatch();

        assertFalse(a1.isParked());
        assertEquals(1, a1.getAttempts());
        assertTrue(!a1.getFirstFailedAt().isBefore(before), "the window starts at the first failure");
        assertTrue(a1.getNextAttemptAt().isAfter(a1.getFirstFailedAt().plusMillis(400)), "backs off 500 ms first");
        verify(deadLetterPublisher, never()).deadLetter(any(), any(), any());
    }

    // SPEC-0077 AC-7: once the window has passed, a retryable failure is dead-lettered too.
    @Test
    void retryableFailurePastTheWindowIsDeadLettered() {
        OutboxMessage a1 = message(1L, "A");
        a1.recordRetryableFailure("earlier", Instant.now().minus(Duration.ofMinutes(3)), Duration.ZERO);
        claim(a1);
        publisher.answer = m -> failed("database unavailable");

        relay.drainBatch();

        assertTrue(a1.isParked());
        verify(deadLetterPublisher).deadLetter(org.mockito.ArgumentMatchers.eq(a1), any(), any());
    }

    /**
     * SPEC-0180 AC-6: a row stored before the packages were renamed names a class outside the message
     * package. It is never published; it fails like any row without a record until its window has passed.
     */
    @Test
    void aRowOfTheFormerMessagePackageIsRefused() {
        String formerType = String.join(".", "org", "example", "common.model.msg.OrderExecution");
        OutboxMessage row = OutboxMessage.builder().id(1L).aggregateType(OutboxMessage.AggregateType.PROJECTION)
                .messageKey("A").topic("oms_order_executions").payloadType(formerType).payload(new byte[] {0})
                .createdAt(Instant.now()).attempts(0).build();
        OutboxPayloads payloads = new OutboxPayloads(null, null, null, null,
                new OutboxRecordMapper(null, null, null, new AvroPayloadCodec()), null);
        relay.shutdown();
        relay = new OutboxRelay(outboxRepository, publisher, payloads, meterRegistry, leadership, TransactionOperations.withoutTransaction(), POLICY, deadLetterPublisher, 100, MAX_ATTEMPTS, 5_000, clock, slaRecorder);
        claim(row);

        relay.drainBatch();

        assertTrue(row.getLastError().startsWith("Payload type outside "), row.getLastError());
        assertTrue(row.getLastError().endsWith(formerType), row.getLastError());
        assertFalse(row.isParked());

        org.springframework.test.util.ReflectionTestUtils.setField(row, "firstFailedAt", Instant.now().minus(Duration.ofMinutes(3)));
        relay.drainBatch();

        assertTrue(row.isParked());
        assertKept(row);
        assertEquals(List.of(), publisher.sentIds());
    }

    // SPEC-0077 (design D-6): the attempt backstop dead-letters within the window too.
    @Test
    void theAttemptBackstopDeadLettersWithinTheWindow() {
        OutboxMessage a1 = message(1L, "A");
        for (int i = 0; i < MAX_ATTEMPTS - 1; i++) {
            a1.recordRetryableFailure("earlier", Instant.now(), Duration.ZERO);
        }
        claim(a1);
        publisher.answer = m -> failed("database unavailable");

        relay.drainBatch();

        assertEquals(MAX_ATTEMPTS, a1.getAttempts());
        assertTrue(a1.isParked());
    }

    // SPEC-0077: a dead-letter topic that cannot be reached leaves the row to be tried again.
    @Test
    void anUnreachableDeadLetterTopicLeavesTheRowPending() {
        OutboxMessage a1 = message(1L, "A");
        claim(a1);
        publisher.answer = m -> CompletableFuture.failedFuture(new IllegalArgumentException("bad value"));
        org.mockito.Mockito.doReturn(new OutboxDeadLetterPublisher.Outcome.Unreachable(new java.io.IOException("down")))
                .when(deadLetterPublisher).deadLetter(any(), any(), any());

        relay.drainBatch();

        assertFalse(a1.isParked());
    }

    // SPEC-0077: a dead-letter topic that refuses the row parks it without a topic.
    @Test
    void aRefusedDeadLetterParksTheRowWithoutATopic() {
        OutboxMessage a1 = message(1L, "A");
        claim(a1);
        publisher.answer = m -> CompletableFuture.failedFuture(new IllegalArgumentException("bad value"));
        org.mockito.Mockito.doReturn(new OutboxDeadLetterPublisher.Outcome.Refused(new IllegalArgumentException("too large")))
                .when(deadLetterPublisher).deadLetter(any(), any(), any());

        relay.drainBatch();

        assertTrue(a1.isParked());
        assertEquals(null, a1.getDeadLetterTopic());
        assertTrue(a1.getLastError().contains("refused"), a1.getLastError());
    }

    // AC-3
    @Test
    void aggregatesAreInFlightTogether() {
        List<OutboxMessage> rows = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            rows.add(message(i, "AGG-" + i));
        }
        claim(rows.toArray(OutboxMessage[]::new));
        publisher.answer = m -> publisher.ackAfter(m, Duration.ofMillis(200));

        long started = System.nanoTime();
        relay.drainBatch();
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertEquals(20, publisher.sentIds().size());
        assertTrue(took.compareTo(Duration.ofSeconds(2)) < 0, "sequential would take 4 s, took " + took);
        assertTrue(publisher.maxInFlight.get() > 1, "in flight together: " + publisher.maxInFlight.get());
        rows.forEach(row -> assertDeleted(row));
    }

    // AC-5
    @Test
    void oldestAgeIsZeroWhenNothingPending() {
        when(outboxRepository.findOldestPendingCreatedAt())
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(Instant.now().minusSeconds(5)));

        assertEquals(0.0, oldestAge());
        assertTrue(oldestAge() >= 5.0, "the oldest pending row is five seconds old");
    }

    // ----------------------------------------------------------------------------------------

    private double oldestAge() {
        return meterRegistry.get("oms.outbox.oldest.age").gauge().value();
    }

    // --- SPEC-0048: one leader, serial drains, draining while full -------------------------------

    @Test
    void aFollowerDoesNothing() {
        when(leadership.holds(Role.OUTBOX_RELAY)).thenReturn(false);

        relay.drainAll();

        verify(outboxRepository, never()).claimPending(any());
    }

    @Test
    void aFullBatchIsFollowedByAnotherAtOnce() {
        when(leadership.holds(Role.OUTBOX_RELAY)).thenReturn(true);
        relay = new OutboxRelay(outboxRepository, publisher, PASS_THROUGH, meterRegistry, leadership, TransactionOperations.withoutTransaction(), POLICY, deadLetterPublisher, 2, MAX_ATTEMPTS, 5_000, clock, slaRecorder);
        when(outboxRepository.claimPending(any()))
                .thenReturn(List.of(message(1L, "A"), message(2L, "B")))
                .thenReturn(List.of(message(3L, "C"), message(4L, "D")))
                .thenReturn(List.of(message(5L, "E")));

        relay.drainAll();

        assertEquals(List.of(1L, 2L, 3L, 4L, 5L), publisher.sentIds().stream().sorted().toList(),
                "every row in one drain, not one batch per poll");
        verify(outboxRepository, org.mockito.Mockito.times(3)).claimPending(any());
    }

    @Test
    void drainsOfOneInstanceNeverOverlap() throws Exception {
        when(leadership.holds(Role.OUTBOX_RELAY)).thenReturn(true);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        when(outboxRepository.claimPending(any())).thenAnswer(invocation -> {
            maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
            calls.incrementAndGet();
            Thread.sleep(20);
            running.decrementAndGet();
            return List.of();
        });

        var pool = Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Future<?>> drains = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                drains.add(pool.submit(relay::drainAll));
            }
            for (var drain : drains) {
                drain.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, maxRunning.get(), "one drain at a time");
        assertTrue(calls.get() >= 1);
    }

    // --- SPEC-0048 review: leader handover -----------------------------------------------------

    @Test
    void leadershipIsCheckedAgainBeforeEveryBatch() {
        // Leader when the drain starts and for its first batch, then the lock is lost.
        when(leadership.holds(Role.OUTBOX_RELAY)).thenReturn(true, true, false);
        relay = new OutboxRelay(outboxRepository, publisher, PASS_THROUGH, meterRegistry, leadership, TransactionOperations.withoutTransaction(), POLICY, deadLetterPublisher, 2, MAX_ATTEMPTS, 5_000, clock, slaRecorder);
        when(outboxRepository.claimPending(any()))
                .thenReturn(List.of(message(1L, "A"), message(2L, "B")))
                .thenReturn(List.of(message(3L, "C"), message(4L, "D")));

        relay.drainAll();

        verify(outboxRepository, org.mockito.Mockito.times(1)).claimPending(any());
        assertEquals(1.0, meterRegistry.get("oms.outbox.drains").counter().count(), "one batch claimed");
    }

    @Test
    void stopWaitsForARunningDrainAndRefusesNewOnes() throws Exception {
        when(leadership.holds(Role.OUTBOX_RELAY)).thenReturn(true);
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        when(outboxRepository.claimPending(any())).thenAnswer(invocation -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return List.of();
        });
        Thread drain = Thread.ofPlatform().start(relay::drainAll);
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        Thread stopping = Thread.ofPlatform().start(relay::stop);
        stopping.join(300);
        assertTrue(stopping.isAlive(), "stop waits for the running drain before leadership may be released");
        release.countDown();
        stopping.join(5_000);
        drain.join(5_000);
        assertFalse(stopping.isAlive());
        assertFalse(relay.isRunning());

        relay.drainAll();
        verify(outboxRepository, org.mockito.Mockito.times(1)).claimPending(any());
    }

    private void claim(OutboxMessage... rows) {
        when(outboxRepository.claimPending(any())).thenReturn(List.of(rows));
    }

    private static OutboxMessage message(long id, String aggregate) {
        return message(id, aggregate, "oms_orders");
    }

    private static OutboxMessage message(long id, String aggregate, String topic) {
        return OutboxMessage.builder()
                .id(id)
                .aggregateType(OutboxMessage.AggregateType.ORDER)
                .messageKey(aggregate)
                .topic(topic)
                .orderPayload(Order.builder().orderId(aggregate).build())
                .createdAt(Instant.now())
                .attempts(0)
                .build();
    }

    private static CompletableFuture<SendResult<String, Object>> acked(OutboxMessage message) {
        return CompletableFuture.completedFuture(null);
    }

    private static CompletableFuture<SendResult<String, Object>> failed(String error) {
        return CompletableFuture.failedFuture(new IllegalStateException(error));
    }

    /** Completes like {@code outcome}, but only after the send has returned. */
    private CompletableFuture<SendResult<String, Object>> later(CompletableFuture<SendResult<String, Object>> outcome) {
        CompletableFuture<SendResult<String, Object>> future = new CompletableFuture<>();
        publisher.scheduler.schedule(
                () -> outcome.whenComplete((result, failure) -> {
                    if (failure != null) {
                        future.completeExceptionally(failure);
                    } else {
                        future.complete(result);
                    }
                }),
                50, TimeUnit.MILLISECONDS);
        return future;
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            Thread.sleep(10);
        }
    }

    /** Records what is sent, in order, and answers with whatever the test sets. */
    private static final class FakePublisher extends MessagePublisher {

        final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4);
        final AtomicInteger inFlight = new AtomicInteger();
        final AtomicInteger maxInFlight = new AtomicInteger();
        private final List<Long> sent = java.util.Collections.synchronizedList(new ArrayList<>());
        volatile Function<OutboxMessage, CompletableFuture<SendResult<String, Object>>> answer = OutboxRelayTest::acked;

        FakePublisher() {
            super(null, null, null, null, null, null);
        }

        @Override
        public CompletableFuture<SendResult<String, Object>> publishAsync(OutboxMessage message, Object record) {
            sent.add(message.getId());
            return answer.apply(message);
        }

        CompletableFuture<SendResult<String, Object>> ackAfter(OutboxMessage message, Duration delay) {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            CompletableFuture<SendResult<String, Object>> future = new CompletableFuture<>();
            scheduler.schedule(() -> {
                inFlight.decrementAndGet();
                future.complete(null);
            }, delay.toMillis(), TimeUnit.MILLISECONDS);
            return future;
        }

        List<Long> sentIds() {
            synchronized (sent) {
                return List.copyOf(sent);
            }
        }
    }
}
