package org.example.streaming.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.example.common.model.msg.Execution;
import org.example.common.model.msg.OrderMessage;
import org.example.common.model.query.OrderDto;
import org.example.streaming.client.OmsQueryClient;
import org.example.streaming.mapper.ExecutionMessageMapper;
import org.example.streaming.mapper.OrderMessageMapper;
import org.example.streaming.model.ExecutionDto;
import org.example.streaming.model.ExecutionEvent;
import org.example.streaming.model.OrderEvent;
import org.example.streaming.model.StreamFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.kafka.receiver.KafkaReceiver;
import reactor.kafka.receiver.ReceiverOffset;
import reactor.kafka.receiver.ReceiverRecord;
import reactor.test.StepVerifier;

/**
 * The stream provider holds no state (SPEC-0071): snapshots come from oms-core at each
 * subscription, live events from Kafka ({@code oms_orders}, {@code oms_executions}), and the only
 * deduplication is per subscription, against the versions its snapshot saw (SPEC-0018, SPEC-0057).
 */
class KafkaEventStreamProviderTest {

    private static final String TOKEN = "subscriber-token";

    /** A subscriber entitled to every account (SPEC-0105), which every test not about entitlements uses. */
    private static final Subscriber ALL_ACCOUNTS = new Subscriber(org.example.streaming.security.AccountEntitlement.ALL, TOKEN);

    /** A subscriber entitled to account A1 only (SPEC-0105). */
    private static final Subscriber A1_ONLY = new Subscriber(
            org.example.streaming.security.AccountEntitlement.of(java.util.Set.of("A1")), "a1-token");

    private final Sinks.Many<ReceiverRecord<String, byte[]>> orderRecords =
            Sinks.many().unicast().onBackpressureBuffer();

    private final Sinks.Many<ReceiverRecord<String, byte[]>> fillRecords =
            Sinks.many().unicast().onBackpressureBuffer();

    /**
     * Stands in for the Avro decoder: records carry a placeholder as their value, decoded back to the
     * object the test built (partial objects, which Avro would refuse to encode). SPEC-0077.
     */
    private static final class ObjectDecoder extends org.example.streaming.kafka.AvroRecordDecoder {
        private final java.util.Map<String, Object> objects = new java.util.concurrent.ConcurrentHashMap<>();
        private final java.util.concurrent.atomic.AtomicLong ids = new java.util.concurrent.atomic.AtomicLong();

        ObjectDecoder() {
            super("mock://provider-unit");
        }

        byte[] encode(Object value) {
            String id = "obj-" + ids.incrementAndGet();
            objects.put(id, value);
            return id.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }

        @Override
        public <T> T decode(String topic, byte[] value, Class<T> type) {
            return type.cast(objects.get(new String(value, java.nio.charset.StandardCharsets.UTF_8)));
        }
    }

    private final ObjectDecoder decoder = new ObjectDecoder();

    private KafkaEventStreamProvider provider;

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @AfterEach
    void tearDown() {
        if (provider != null) {
            provider.shutdown();
        }
    }

    /**
     * SPEC-0018 AC-4. The snapshot reports each order's latest event version; a live event at or
     * below that version for the same order is already in the snapshot (or older), while newer
     * events and other orders' events must pass.
     */
    @Test
    void snapshotDeduplicatesLiveEventsPerOrderByVersion() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(orderSnapshot(2, snapshotOrder("A", 3L), snapshotOrder("B", 1L)));
        provider = startProvider(queryClient);

        StepVerifier.create(
                        provider.getOrderEventStream(StreamFilter.builder().includeSnapshot(true).build(), ALL_ACCOUNTS)
                                .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT A 3", "SNAPSHOT B 1", "SNAPSHOT_END 2")
                .then(() -> {
                    emit("A", 2);
                    emit("A", 3);
                    emit("A", 4);
                    emit("B", 3);
                })
                .expectNext("UPDATE A 4", "UPDATE B 3")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0149 AC-11: a version that arrives again after a newer one is not sent to anyone. */
    @Test
    void aLateVersionIsNotEmitted() {
        provider = startProvider(mock(OmsQueryClient.class));

        StepVerifier.create(provider.getOrderEventStream(null, ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .then(() -> {
                    emit("A", 4);
                    emit("A", 5);
                    emit("A", 4);
                    emit("B", 1);
                })
                .expectNext("UPDATE A 4", "UPDATE A 5", "UPDATE B 1")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
        assertEquals(1.0, meters.counter("streaming.order.events.dropped", "reason", "late-version").count());
    }

    /** SPEC-0094 AC-8. Snapshot rows from the query API carry their notices; none is an empty list. */
    @Test
    void convertsQueryNotices() {
        java.time.Instant time = java.time.Instant.parse("2026-12-04T10:00:00Z");
        OrderDto withNotice = snapshotOrder("A", 1L).notices(java.util.List.of(new org.example.common.model.query.OrderNotice()
                .type("VENUE_REJECT")
                .severity(org.example.common.model.query.NoticeSeverity.ERROR)
                .text("Unknown symbol ZZZZ")
                .time(time.atOffset(java.time.ZoneOffset.UTC))));
        OrderDto without = snapshotOrder("B", 1L).notices(null);
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any())).thenReturn(orderSnapshot(2, withNotice, without));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.builder().includeSnapshot(true).build(), ALL_ACCOUNTS).take(2))
                .assertNext(event -> assertEquals(
                        java.util.List.of(new org.example.streaming.model.OrderDto.Notice("VENUE_REJECT", "ERROR", "Unknown symbol ZZZZ", time)),
                        event.getOrder().getNotices()))
                .assertNext(event -> assertEquals(java.util.List.of(), event.getOrder().getNotices()))
                .verifyComplete();
    }

    /** SPEC-0114 AC-1. A rejected order from the query snapshot carries its reject reason, as it does live. */
    @Test
    void snapshotCarriesRejectReason() {
        OrderDto rejected = snapshotOrder("A", 2L)
                .state(org.example.common.model.query.State.REJ)
                .rejectReason("Unknown symbol ZZZZ");
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any())).thenReturn(orderSnapshot(1, rejected));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.builder().includeSnapshot(true).build(), ALL_ACCOUNTS).take(1))
                .assertNext(event -> {
                    assertEquals("SNAPSHOT A 2", describe(event));
                    assertEquals("REJ", event.getOrder().getState());
                    assertEquals("Unknown symbol ZZZZ", event.getOrder().getRejectReason());
                })
                .verifyComplete();
    }

    /** SPEC-0114 AC-2. A snapshot order without a reject reason has none, not a placeholder. */
    @Test
    void snapshotWithoutRejectReasonHasNone() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any())).thenReturn(orderSnapshot(1, snapshotOrder("B", 1L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.builder().includeSnapshot(true).build(), ALL_ACCOUNTS).take(1))
                .assertNext(event -> assertNull(event.getOrder().getRejectReason()))
                .verifyComplete();
    }

    /** SPEC-0114 AC-4. A snapshot order's sequence number is its event version, as a live order's is its eventId. */
    @Test
    void snapshotSequenceNumberIsTheEventVersion() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(orderSnapshot(2, snapshotOrder("A", 7L), snapshotOrder("B", null)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.builder().includeSnapshot(true).build(), ALL_ACCOUNTS).take(2))
                .assertNext(event -> {
                    assertEquals(7L, event.getSequenceNumber());
                    assertEquals(7L, event.getOrder().getSequenceNumber());
                })
                .assertNext(event -> {
                    assertNull(event.getSequenceNumber());
                    assertNull(event.getOrder().getSequenceNumber());
                })
                .verifyComplete();
    }

    /**
     * SPEC-0114 AC-3. The same rejected order from the query snapshot and from oms_orders converts to
     * the same reject reason and sequence number.
     */
    @Test
    void snapshotAndLiveAgreeOnRejectReasonAndSequence() {
        OrderDto queryRow = snapshotOrder("A", 5L)
                .state(org.example.common.model.query.State.REJ)
                .rejectReason("Unknown symbol ZZZZ");
        OrderMessage message = new OrderMessage();
        message.setOrderId("A");
        message.setRootOrderId("A");
        message.setEventId(5L);
        message.setState(org.example.common.model.msg.State.REJ);
        message.setRejectReason("Unknown symbol ZZZZ");
        org.example.streaming.model.OrderDto live = new OrderMessageMapper().toOrderDto(message);

        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any())).thenReturn(orderSnapshot(1, queryRow));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.builder().includeSnapshot(true).build(), ALL_ACCOUNTS).take(1))
                .assertNext(event -> {
                    org.example.streaming.model.OrderDto snapshot = event.getOrder();
                    assertEquals("Unknown symbol ZZZZ", snapshot.getRejectReason());
                    assertEquals(live.getRejectReason(), snapshot.getRejectReason());
                    assertEquals(5L, snapshot.getSequenceNumber());
                    assertEquals(live.getSequenceNumber(), snapshot.getSequenceNumber());
                })
                .verifyComplete();
    }

    /** SPEC-0057 AC-3. The order snapshot is the client's, limited, then the matching count. */
    @Test
    void orderSnapshotIsLimitedAndEndsWithMatchingCount() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        StreamFilter filter = StreamFilter.builder().includeSnapshot(true).snapshotLimit(2).build();
        when(queryClient.fetchOrderSnapshot(eq(filter), eq(2), eq(TOKEN)))
                .thenReturn(orderSnapshot(8300, snapshotOrder("C", 1L), snapshotOrder("B", 1L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(filter, ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT C 1", "SNAPSHOT B 1", "SNAPSHOT_END 8300")
                .then(() -> emit("D", 1))
                .expectNext("UPDATE D 1")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0071 AC-1. The execution snapshot is the execution search's answer for the stream's filter
     * and limit, in its order (newest stored first), then the marker with its matching count.
     */
    @Test
    void executionSnapshotComesFromTheSearchAndEndsWithItsCount() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        StreamFilter filter = StreamFilter.builder().includeSnapshot(true).snapshotLimit(2)
                .filters(StreamFilter.eq("symbol", "AAPL").getFilters()).build();
        when(queryClient.fetchExecutionSnapshot(eq(filter), eq(2), eq(TOKEN)))
                .thenReturn(executionSnapshot(7, stored("B", "E1", 5L), stored("A", "E2", 2L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getExecutionEventStream(filter, ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT B/E1 AAPL", "SNAPSHOT A/E2 AAPL", "SNAPSHOT_END 7")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
        verify(queryClient).fetchExecutionSnapshot(eq(filter), eq(2), eq(TOKEN));
    }

    /**
     * SPEC-0071 AC-2. The snapshot is read at each subscription: a fill deleted from the database since
     * the last one is not shown again, without a restart.
     */
    @Test
    void executionSnapshotIsReadAtEachSubscription() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchExecutionSnapshot(any(), anyInt(), any()))
                .thenReturn(executionSnapshot(2, stored("A", "E2", 2L), stored("A", "E1", 1L)))
                .thenReturn(executionSnapshot(1, stored("A", "E2", 2L)));
        provider = startProvider(queryClient);
        StreamFilter withSnapshot = StreamFilter.withSnapshot();

        StepVerifier.create(provider.getExecutionEventStream(withSnapshot, ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT A/E2 AAPL", "SNAPSHOT A/E1 AAPL", "SNAPSHOT_END 2")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
        StepVerifier.create(provider.getExecutionEventStream(withSnapshot, ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT A/E2 AAPL", "SNAPSHOT_END 1")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0105 AC-7. Live orders and fills reach a subscriber only for its entitled accounts; an
     * all-accounts subscriber gets every one, including records without an account, which a
     * restricted subscriber never gets. The snapshot comes from oms-core (already entitled, read with
     * the subscriber's token) and SNAPSHOT_END is never dropped.
     */
    @Test
    void liveEventsFilteredByEntitlement() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), eq("a1-token")))
                .thenReturn(orderSnapshot(1, snapshotOrder("S", 1L)));
        when(queryClient.fetchExecutionSnapshot(any(), anyInt(), eq("a1-token")))
                .thenReturn(executionSnapshot(1, stored("S", "S-E1", 1L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.withSnapshot(), A1_ONLY)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT S 1", "SNAPSHOT_END 1")
                .then(() -> {
                    emitFor("X", 1, "A1");
                    emitFor("Y", 1, "A2");
                    emitFor("Z", 1, null);
                })
                .expectNext("UPDATE X 1")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));

        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.withSnapshot(), A1_ONLY)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT S/S-E1 AAPL", "SNAPSHOT_END 1")
                .then(() -> {
                    emitFillFor("X", "X-E1", 2L, "A1");
                    emitFillFor("Y", "Y-E1", 2L, "A2");
                    emitFillFor("Z", "Z-E1", 2L, null);
                })
                .expectNext("F X/X-E1 AAPL")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.liveOnly(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .then(() -> {
                    emitFor("X", 2, "A1");
                    emitFor("Y", 2, "A2");
                    emitFor("Z", 2, null);
                })
                .expectNext("UPDATE X 2", "UPDATE Y 2", "UPDATE Z 2")
                .thenCancel()
                .verify(Duration.ofSeconds(5));

        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.liveOnly(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .then(() -> {
                    emitFillFor("X", "X-E2", 3L, "A1");
                    emitFillFor("Y", "Y-E2", 3L, "A2");
                    emitFillFor("Z", "Z-E2", 3L, null);
                })
                .expectNext("F X/X-E2 AAPL", "F Y/Y-E2 AAPL", "F Z/Z-E2 AAPL")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0071 AC-3. Live fills are the Execution records of oms_executions, with their instrument. */
    @Test
    void liveExecutionsComeFromTheExecutionRecord() {
        provider = startProvider(mock(OmsQueryClient.class));

        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.liveOnly(), ALL_ACCOUNTS))
                .then(() -> emitFill("A", "E1", 3L))
                .assertNext(event -> {
                    assertEquals("F", event.getEventType());
                    assertEquals("A", event.getOrderId());
                    assertEquals("E1", event.getExecId());
                    assertEquals("AAPL", event.getExecution().getSymbol());
                    assertEquals(0, BigDecimal.TEN.compareTo(event.getExecution().getLastQty()));
                    assertEquals(3L, event.getExecution().getOrderVersion());
                })
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0071 AC-4 (SPEC-0057 AC-8). A live fill at or below the version the subscription's snapshot
     * saw for that (orderId, execId) is already shown; a higher version, or another fill, is new.
     */
    @Test
    void liveFillAtOrBelowTheSnapshotVersionIsNotEmitted() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchExecutionSnapshot(any(), anyInt(), any()))
                .thenReturn(executionSnapshot(1, stored("A", "E1", 3L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT A/E1 AAPL", "SNAPSHOT_END 1")
                .then(() -> {
                    emitFill("A", "E1", 2L);
                    emitFill("A", "E1", 3L);
                    emitFill("A", "E1", 4L);
                    emitFill("B", "E1", 1L);
                })
                .expectNext("F A/E1 AAPL", "F B/E1 AAPL")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0071 (review): a filter on the fill's own fields applies to live fills as it does to the
     * snapshot (which passes it to the execution search): symbol and securityId (SPEC-0069), and
     * status — every fill on oms_executions is an applied one.
     */
    @Test
    void liveFillsAreFilteredOnTheirInstrumentAndStatus() {
        provider = startProvider(mock(OmsQueryClient.class));
        StreamFilter aaplApplied = StreamFilter.builder().includeSnapshot(false)
                .filters(java.util.List.of(
                        org.example.streaming.model.FilterCondition.eq("symbol", "AAPL"),
                        org.example.streaming.model.FilterCondition.eq("status", "APPLIED")))
                .build();

        StepVerifier.create(provider.getExecutionEventStream(aaplApplied, ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .then(() -> {
                    emitFill("A", "E1", 1L, "MSFT");
                    emitFill("A", "E2", 2L, "AAPL");
                })
                .expectNext("F A/E2 AAPL")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.builder().includeSnapshot(false)
                                .filters(java.util.List.of(org.example.streaming.model.FilterCondition.eq("status", "BUSTED")))
                                .build(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .then(() -> emitFill("B", "E1", 1L, "AAPL"))
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0071 AC-5. Without oms-core there is no snapshot to serve: the subscription errors. */
    @Test
    void snapshotFailsWhenOmsCoreFails() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        IllegalStateException down = new IllegalStateException("oms-core down");
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(new OmsQueryClient.OrderSnapshot(Flux.error(down), Mono.error(down)));
        when(queryClient.fetchExecutionSnapshot(any(), anyInt(), any()))
                .thenReturn(new OmsQueryClient.ExecutionSnapshot(Flux.error(down), Mono.error(down)));
        provider = startProvider(queryClient);
        emit("A", 1);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS))
                .expectErrorMessage("oms-core down")
                .verify(Duration.ofSeconds(5));
        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS))
                .expectErrorMessage("oms-core down")
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0071 AC-5 and SPEC-0057 AC-4. A live-only stream never asks oms-core and sends no snapshot. */
    @Test
    void liveOnlyStreamNeedsNoOmsCore() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.liveOnly(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .then(() -> emitFill("A", "E2", 2L))
                .recordWith(ArrayList::new)
                .thenConsumeWhile(event -> !event.equals("F A/E2 AAPL"))
                .consumeRecordedWith(events -> assertTrue(
                        events.stream().noneMatch(event -> event.startsWith("SNAPSHOT")), events.toString()))
                .expectNext("F A/E2 AAPL")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
        StepVerifier.create(provider.getOrderEventStream(StreamFilter.liveOnly(), ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .then(() -> emit("O", 1))
                .expectNext("UPDATE O 1")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
        verifyNoInteractions(queryClient);
    }

    /** SPEC-0071 AC-6. Nothing is loaded at startup: there is no cache to warm. */
    @Test
    void startupCallsNoOmsCore() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        provider = startProvider(queryClient);

        verifyNoInteractions(queryClient);
    }

    /**
     * SPEC-0057 AC-6. A client that stops requesting must not make the server buffer without limit: past
     * the per-subscriber bound its stream ends with an error, and the overflow is counted.
     */
    @Test
    void slowSubscriberOverflowEndsTheStream() {
        provider = startProvider(mock(OmsQueryClient.class));
        ReflectionTestUtils.setField(provider, "maxPendingPerSubscriber", 5);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.liveOnly(), ALL_ACCOUNTS), 0)
                .then(() -> {
                    for (int i = 1; i <= 10; i++) {
                        emit("O-" + i, 1);
                    }
                })
                .thenAwait(Duration.ofMillis(200))
                .thenRequest(Long.MAX_VALUE)
                .expectNextCount(5)
                .expectError(IllegalStateException.class)
                .verify(Duration.ofSeconds(5));
        assertEquals(1.0, meters.counter("oms.streaming.subscriber.overflow", "route", "orders.stream").count());
    }

    /** SPEC-0057 AC-6. A subscriber that keeps up is never cut off, however many events pass. */
    @Test
    void subscriberThatKeepsUpIsNotCutOff() {
        provider = startProvider(mock(OmsQueryClient.class));
        ReflectionTestUtils.setField(provider, "maxPendingPerSubscriber", 5);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.liveOnly(), ALL_ACCOUNTS))
                .then(() -> {
                    for (int i = 1; i <= 20; i++) {
                        emit("O-" + i, 1);
                    }
                })
                .expectNextCount(20)
                .thenCancel()
                .verify(Duration.ofSeconds(5));
        assertEquals(0.0, meters.counter("oms.streaming.subscriber.overflow", "route", "orders.stream").count());
    }

    /**
     * SPEC-0092 AC-1. The service keeps no past events: an order whose events were consumed before the
     * subscription, and which the snapshot no longer holds (its row was deleted), is not sent.
     */
    @Test
    void consumedEventsForOrdersMissingFromTheSnapshotAreNotSent() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(orderSnapshot(1, snapshotOrder("A", 1L)));
        provider = startProvider(queryClient);
        emit("X", 1);
        emit("X", 2);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT A 1", "SNAPSHOT_END 1")
                .expectNoEvent(Duration.ofMillis(300))
                .then(() -> emit("Y", 1))
                .expectNext("UPDATE Y 1")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0092 AC-2. The same for fills: a fill consumed earlier and gone from the database is not sent. */
    @Test
    void consumedFillsMissingFromTheSnapshotAreNotSent() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchExecutionSnapshot(any(), anyInt(), any()))
                .thenReturn(executionSnapshot(1, stored("A", "E1", 1L)));
        provider = startProvider(queryClient);
        emitFill("X", "E9", 1L);

        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT A/E1 AAPL", "SNAPSHOT_END 1")
                .expectNoEvent(Duration.ofMillis(300))
                .then(() -> emitFill("Y", "E1", 1L))
                .expectNext("F Y/E1 AAPL")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0092 AC-3. Without a snapshot, a subscriber gets only events consumed after it subscribed. */
    @Test
    void liveOnlySubscriberGetsNoEarlierEvents() {
        provider = startProvider(mock(OmsQueryClient.class));
        emit("X", 1);
        emitFill("X", "E1", 1L);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.liveOnly(), ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .expectSubscription()
                .expectNoEvent(Duration.ofMillis(300))
                .then(() -> emit("Y", 1))
                .expectNext("UPDATE Y 1")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.liveOnly(), ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .expectSubscription()
                .expectNoEvent(Duration.ofMillis(300))
                .then(() -> emitFill("Y", "E1", 1L))
                .expectNext("F Y/E1 AAPL")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0092 AC-4. The live stream is attached before the snapshot is read: order events consumed
     * while the read is in progress are held and follow SNAPSHOT_END, all of them, in order — more
     * than the 100 the former replay could cover.
     */
    @Test
    void orderEventsDuringTheSnapshotReadFollowSnapshotEnd() {
        Sinks.Empty<Void> snapshotRead = Sinks.empty();
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(heldOrderSnapshot(snapshotRead, snapshotOrder("A", 1L)));
        provider = startProvider(queryClient);
        java.util.List<String> during = new ArrayList<>();
        for (int i = 1; i <= 150; i++) {
            during.add("UPDATE O-" + i + " 1");
        }

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectSubscription()
                .then(() -> {
                    for (int i = 1; i <= 150; i++) {
                        emit("O-" + i, 1);
                    }
                    snapshotRead.tryEmitEmpty();
                })
                .expectNext("SNAPSHOT A 1", "SNAPSHOT_END 1")
                .expectNextSequence(during)
                .expectNoEvent(Duration.ofMillis(200))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0092 AC-5. The same for fills consumed while the execution snapshot is read. */
    @Test
    void fillsDuringTheSnapshotReadFollowSnapshotEnd() {
        Sinks.Empty<Void> snapshotRead = Sinks.empty();
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchExecutionSnapshot(any(), anyInt(), any()))
                .thenReturn(heldExecutionSnapshot(snapshotRead, stored("A", "E1", 1L)));
        provider = startProvider(queryClient);
        java.util.List<String> during = new ArrayList<>();
        for (int i = 1; i <= 150; i++) {
            during.add("F O-" + i + "/E1 AAPL");
        }

        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectSubscription()
                .then(() -> {
                    for (int i = 1; i <= 150; i++) {
                        emitFill("O-" + i, "E1", 1L);
                    }
                    snapshotRead.tryEmitEmpty();
                })
                .expectNext("SNAPSHOT A/E1 AAPL", "SNAPSHOT_END 1")
                .expectNextSequence(during)
                .expectNoEvent(Duration.ofMillis(200))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0092 AC-6. An event consumed during the snapshot read, at or below the version the snapshot
     * then shows for that order or fill, is already in it and is not sent; a newer one is.
     */
    @Test
    void eventsDuringTheSnapshotReadAtOrBelowItsVersionAreDropped() {
        Sinks.Empty<Void> ordersRead = Sinks.empty();
        Sinks.Empty<Void> fillsRead = Sinks.empty();
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(heldOrderSnapshot(ordersRead, snapshotOrder("A", 3L)));
        when(queryClient.fetchExecutionSnapshot(any(), anyInt(), any()))
                .thenReturn(heldExecutionSnapshot(fillsRead, stored("A", "E1", 3L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectSubscription()
                .then(() -> {
                    emit("A", 2);
                    emit("A", 3);
                    emit("A", 4);
                    ordersRead.tryEmitEmpty();
                })
                .expectNext("SNAPSHOT A 3", "SNAPSHOT_END 1", "UPDATE A 4")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectSubscription()
                .then(() -> {
                    emitFill("A", "E1", 3L);
                    emitFill("A", "E2", 4L);
                    fillsRead.tryEmitEmpty();
                })
                .expectNext("SNAPSHOT A/E1 AAPL", "SNAPSHOT_END 1", "F A/E2 AAPL")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0092 AC-7. Events held during the snapshot read count toward the per-subscriber bound
     * (SPEC-0057): a subscriber that requests nothing is cut off past it, and the overflow is counted.
     */
    @Test
    void overflowDuringTheSnapshotReadEndsTheStream() {
        Sinks.Empty<Void> snapshotRead = Sinks.empty();
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(heldOrderSnapshot(snapshotRead, snapshotOrder("A", 1L)));
        provider = startProvider(queryClient);
        ReflectionTestUtils.setField(provider, "maxPendingPerSubscriber", 5);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS), 0)
                .expectSubscription()
                .then(() -> {
                    for (int i = 1; i <= 50; i++) {
                        emit("O-" + i, 1);
                    }
                    snapshotRead.tryEmitEmpty();
                })
                .thenAwait(Duration.ofMillis(200))
                .thenRequest(Long.MAX_VALUE)
                .thenConsumeWhile(event -> true)
                .expectError(IllegalStateException.class)
                .verify(Duration.ofSeconds(5));
        assertEquals(1.0, meters.counter("oms.streaming.subscriber.overflow", "route", "orders.stream").count());
    }

    /** An order snapshot whose rows are read only once {@code read} completes: a read in progress. */
    private static OmsQueryClient.OrderSnapshot heldOrderSnapshot(Sinks.Empty<Void> read, OrderDto... rows) {
        return new OmsQueryClient.OrderSnapshot(Flux.just(rows).delaySubscription(read.asMono()),
                Mono.just((long) rows.length));
    }

    /** An execution snapshot whose rows are read only once {@code read} completes. */
    private static OmsQueryClient.ExecutionSnapshot heldExecutionSnapshot(Sinks.Empty<Void> read, ExecutionDto... rows) {
        return new OmsQueryClient.ExecutionSnapshot(Flux.just(rows).delaySubscription(read.asMono()),
                Mono.just((long) rows.length));
    }

    private KafkaEventStreamProvider startProvider(OmsQueryClient queryClient) {
        @SuppressWarnings("unchecked")
        KafkaReceiver<String, byte[]> orderReceiver = mock(KafkaReceiver.class);
        @SuppressWarnings("unchecked")
        KafkaReceiver<String, byte[]> executionReceiver = mock(KafkaReceiver.class);
        when(orderReceiver.receive()).thenReturn(orderRecords.asFlux());
        when(executionReceiver.receive()).thenReturn(fillRecords.asFlux());

        KafkaEventStreamProvider started = new KafkaEventStreamProvider(
                orderReceiver,
                executionReceiver,
                decoder,
                new org.example.streaming.kafka.errors.RecordErrorPolicy(
                        new org.example.kafka.errors.ErrorPolicyProperties("oms-streaming-service",
                                Duration.ofSeconds(1), Duration.ofMillis(50), Duration.ofMillis(200), 2.0),
                        mock(org.example.streaming.kafka.errors.StreamingDeadLetterPublisher.class)),
                queryClient,
                new OrderMessageMapper(),
                new ExecutionMessageMapper(),
                new FilterService(),
                meters,
                new LateVersionFilter(100));
        started.startConsuming();
        return started;
    }

    private void emitFill(String orderId, String execId, long orderVersion) {
        emitFill(orderId, execId, orderVersion, "AAPL");
    }

    private void emitFill(String orderId, String execId, long orderVersion, String symbol) {
        Execution fill = new Execution();
        fill.setOrderId(orderId);
        fill.setRootOrderId(orderId);
        fill.setExecId(execId);
        fill.setSymbol(symbol);
        fill.setLastQty(BigDecimal.TEN);
        fill.setExecType("F");
        fill.setOrderVersion(orderVersion);
        fillRecords.tryEmitNext(new ReceiverRecord<>(
                new ConsumerRecord<>("oms_executions", 0, orderVersion, orderId, decoder.encode(fill)),
                mock(ReceiverOffset.class)));
    }

    /** A live order message of this account (SPEC-0105). */
    private void emitFor(String orderId, long eventId, String account) {
        OrderMessage message = new OrderMessage();
        message.setOrderId(orderId);
        message.setRootOrderId(orderId);
        message.setEventId(eventId);
        message.setAccount(account);
        orderRecords.tryEmitNext(new ReceiverRecord<>(
                new ConsumerRecord<>("oms_orders", 0, eventId, orderId, decoder.encode(message)),
                mock(ReceiverOffset.class)));
    }

    /** A live fill of an order of this account (SPEC-0105). */
    private void emitFillFor(String orderId, String execId, long orderVersion, String account) {
        Execution fill = new Execution();
        fill.setOrderId(orderId);
        fill.setRootOrderId(orderId);
        fill.setExecId(execId);
        fill.setSymbol("AAPL");
        fill.setLastQty(BigDecimal.TEN);
        fill.setExecType("F");
        fill.setOrderVersion(orderVersion);
        fill.setAccount(account);
        fillRecords.tryEmitNext(new ReceiverRecord<>(
                new ConsumerRecord<>("oms_executions", 0, orderVersion, orderId, decoder.encode(fill)),
                mock(ReceiverOffset.class)));
    }

    private void emit(String orderId, long eventId) {
        // The no-arg constructor, not the builder: the builder insists on every field.
        OrderMessage message = new OrderMessage();
        message.setOrderId(orderId);
        message.setRootOrderId(orderId);
        message.setEventId(eventId);
        orderRecords.tryEmitNext(new ReceiverRecord<>(
                new ConsumerRecord<>("oms_orders", 0, eventId, orderId, decoder.encode(message)),
                mock(ReceiverOffset.class)));
    }

    private static OrderDto snapshotOrder(String orderId, Long eventVersion) {
        return OrderDto.builder().id(100L).orderId(orderId).eventVersion(eventVersion).build();
    }

    private static ExecutionDto stored(String orderId, String execId, long orderVersion) {
        return ExecutionDto.builder().orderId(orderId).execId(execId).symbol("AAPL").orderVersion(orderVersion).build();
    }

    private static String describe(OrderEvent event) {
        if (OrderEvent.SNAPSHOT_END.equals(event.getEventType())) {
            return event.getEventType() + " " + event.getSnapshotTotal();
        }
        return event.getEventType() + " " + event.getOrderId() + " " + event.getEventId();
    }

    private static String describe(ExecutionEvent event) {
        if (OrderEvent.SNAPSHOT_END.equals(event.getEventType())) {
            return event.getEventType() + " " + event.getSnapshotTotal();
        }
        return event.getEventType() + " " + event.getOrderId() + "/" + event.getExecId() + " "
                + event.getExecution().getSymbol();
    }

    private static OmsQueryClient.OrderSnapshot orderSnapshot(long matching, OrderDto... newestFirst) {
        return new OmsQueryClient.OrderSnapshot(Flux.just(newestFirst), Mono.just(matching));
    }

    private static OmsQueryClient.ExecutionSnapshot executionSnapshot(long matching, ExecutionDto... newestFirst) {
        return new OmsQueryClient.ExecutionSnapshot(Flux.just(newestFirst), Mono.just(matching));
    }
}
