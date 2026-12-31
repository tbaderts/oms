package org.omslab.streaming.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import java.util.List;
import java.util.ArrayList;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.omslab.common.model.msg.Execution;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.common.model.msg.State;
import org.omslab.common.model.msg.StoredExecutionValues;
import org.omslab.common.model.query.OrderDto;
import org.omslab.streaming.client.OmsQueryClient;
import org.omslab.streaming.kafka.LivePositions;
import org.omslab.streaming.mapper.ExecutionMessageMapper;
import org.omslab.streaming.mapper.OrderMessageMapper;
import org.omslab.streaming.model.ExecutionDto;
import org.omslab.streaming.model.ExecutionEvent;
import org.omslab.streaming.model.FilterCondition;
import org.omslab.streaming.model.OrderEvent;
import org.omslab.streaming.model.StreamFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
    private static final Subscriber ALL_ACCOUNTS = new Subscriber(org.omslab.streaming.security.AccountEntitlement.ALL, TOKEN);

    /** A subscriber entitled to account A1 only (SPEC-0105). */
    private static final Subscriber A1_ONLY = new Subscriber(
            org.omslab.streaming.security.AccountEntitlement.of(java.util.Set.of("A1")), "a1-token");

    private final Sinks.Many<ReceiverRecord<String, byte[]>> orderRecords =
            Sinks.many().unicast().onBackpressureBuffer();

    private final Sinks.Many<ReceiverRecord<String, byte[]>> fillRecords =
            Sinks.many().unicast().onBackpressureBuffer();

    /**
     * Stands in for the Avro decoder: records carry a placeholder as their value, decoded back to the
     * object the test built (partial objects, which Avro would refuse to encode). SPEC-0077.
     */
    private static final class ObjectDecoder extends org.omslab.streaming.kafka.AvroRecordDecoder {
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

    /** Both topics are read, unless a test says otherwise. */
    private final LivePositions positions = mock(LivePositions.class);

    @BeforeEach
    void bothTopicsAreRead() {
        when(positions.isReading()).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        if (provider != null) {
            provider.shutdown();
        }
    }

    /**
     * SPEC-0018 AC-4. The snapshot reports each order's version; a live event at or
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

    /** SPEC-0176 AC-5: the position moves on with each record handled, so that a consumer built again goes on after it. */
    @Test
    void aHandledRecordMovesThePosition() {
        provider = startProvider(mock(OmsQueryClient.class));

        emit("A", 7);
        emitFill("A", "F1", 8);

        verify(positions).handled("oms_orders", 0, 7);
        verify(positions).handled("oms_executions", 0, 8);
    }

    /** SPEC-0176 AC-4: a subscriber would get a snapshot and then miss what is published before the reading starts. */
    @Test
    void aSubscriptionBeforeTheReadingIsRefused() {
        when(positions.isReading()).thenReturn(false);
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS))
                .expectErrorMatches(KafkaEventStreamProviderTest::saysItIsStarting)
                .verify(Duration.ofSeconds(5));
        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS))
                .expectErrorMatches(KafkaEventStreamProviderTest::saysItIsStarting)
                .verify(Duration.ofSeconds(5));
        verifyNoInteractions(queryClient);
    }

    private static boolean saysItIsStarting(Throwable error) {
        return error instanceof NotReadingYetException
                && error.getMessage().equals("The streaming service is starting. Try again in a few seconds.");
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
        OrderDto withNotice = snapshotOrder("A", 1L).notices(java.util.List.of(new org.omslab.common.model.query.OrderNotice()
                .type("VENUE_REJECT")
                .severity(org.omslab.common.model.query.NoticeSeverity.ERROR)
                .text("Unknown symbol ZZZZ")
                .time(time.atOffset(java.time.ZoneOffset.UTC))));
        OrderDto without = snapshotOrder("B", 1L).notices(null);
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any())).thenReturn(orderSnapshot(2, withNotice, without));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.builder().includeSnapshot(true).build(), ALL_ACCOUNTS).take(2))
                .assertNext(event -> assertEquals(
                        java.util.List.of(new org.omslab.streaming.model.OrderDto.Notice("VENUE_REJECT", "ERROR", "Unknown symbol ZZZZ", time)),
                        event.getOrder().getNotices()))
                .assertNext(event -> assertEquals(java.util.List.of(), event.getOrder().getNotices()))
                .verifyComplete();
    }

    /** SPEC-0114 AC-1. A rejected order from the query snapshot carries its reject reason, as it does live. */
    @Test
    void snapshotCarriesRejectReason() {
        OrderDto rejected = snapshotOrder("A", 2L)
                .state(org.omslab.common.model.query.State.REJ)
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

    /** SPEC-0114 AC-4. A snapshot order carries its version, as a live order does. */
    @Test
    void snapshotOrdersCarryTheirVersion() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(orderSnapshot(2, snapshotOrder("A", 7L), snapshotOrder("B", null)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.builder().includeSnapshot(true).build(), ALL_ACCOUNTS).take(2))
                .assertNext(event -> {
                    assertEquals(7L, event.getVersion());
                    assertEquals(7L, event.getOrder().getVersion());
                })
                .assertNext(event -> {
                    assertNull(event.getVersion());
                    assertNull(event.getOrder().getVersion());
                })
                .verifyComplete();
    }

    /**
     * SPEC-0114 AC-3. The same rejected order from the query snapshot and from oms_orders converts to
     * the same reject reason and version.
     */
    @Test
    void snapshotAndLiveAgreeOnRejectReasonAndVersion() {
        OrderDto queryRow = snapshotOrder("A", 5L)
                .state(org.omslab.common.model.query.State.REJ)
                .rejectReason("Unknown symbol ZZZZ");
        OrderMessage message = new OrderMessage();
        message.setOrderId("A");
        message.setRootOrderId("A");
        message.setVersion(5L);
        message.setEventId(905L);
        message.setState(org.omslab.common.model.msg.State.REJ);
        message.setRejectReason("Unknown symbol ZZZZ");
        org.omslab.streaming.model.OrderDto live = new OrderMessageMapper().toOrderDto(message);

        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any())).thenReturn(orderSnapshot(1, queryRow));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.builder().includeSnapshot(true).build(), ALL_ACCOUNTS).take(1))
                .assertNext(event -> {
                    org.omslab.streaming.model.OrderDto snapshot = event.getOrder();
                    assertEquals("Unknown symbol ZZZZ", snapshot.getRejectReason());
                    assertEquals(live.getRejectReason(), snapshot.getRejectReason());
                    assertEquals(5L, snapshot.getVersion());
                    assertEquals(live.getVersion(), snapshot.getVersion());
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
                        org.omslab.streaming.model.FilterCondition.eq("symbol", "AAPL"),
                        org.omslab.streaming.model.FilterCondition.eq("status", "APPLIED")))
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
                                .filters(java.util.List.of(org.omslab.streaming.model.FilterCondition.eq("status", "BUSTED")))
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

    /** SPEC-0169 AC-1. A change that takes a sent order out of the filter is a leave event: id and version, no order. */
    @Test
    void aRowThatStopsMatchingLeaves() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(orderSnapshot(1, snapshotOrder("A", 3L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.eq("state", "LIVE"), ALL_ACCOUNTS))
                .expectNextCount(2) // the row and SNAPSHOT_END
                .then(() -> emitState("A", 4, State.FILLED))
                .assertNext(event -> {
                    assertEquals("LEAVE A 4", describe(event));
                    assertEquals(4L, event.getVersion());
                    assertNull(event.getOrder());
                    assertNotNull(event.getTimestamp());
                })
                .then(() -> {
                    emitState("A", 5, State.CLOSED);
                    emitState("B", 1, State.LIVE);
                })
                .assertNext(event -> assertEquals("UPDATE B 1", describe(event))) // so the leave came once
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0175 AC-4. A row stays while its state is one of the list, and leaves with the first other one. */
    @Test
    void aRowStaysWhileItsStateIsInTheList() {
        provider = startProvider(mock(OmsQueryClient.class));
        StreamFilter open = StreamFilter.builder().includeSnapshot(false).filters(List.of(FilterCondition.builder()
                .field("state").operator(FilterCondition.Operator.IN).value("NEW,UNACK,LIVE").build())).build();

        StepVerifier.create(provider.getOrderEventStream(open, ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .then(() -> {
                    emitState("A", 1, State.NEW);
                    emitState("A", 2, State.UNACK);
                    emitState("A", 3, State.LIVE);
                    emitState("A", 4, State.FILLED);
                    emitState("B", 1, State.NEW);
                })
                .expectNext("UPDATE A 1", "UPDATE A 2", "UPDATE A 3", "LEAVE A 4", "UPDATE B 1")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0169 AC-1. The same on a live-only subscription: the row was sent by a live event. */
    @Test
    void aRowSentLiveLeavesWithoutASnapshot() {
        provider = startProvider(mock(OmsQueryClient.class));

        StepVerifier.create(provider.getOrderEventStream(liveOnly("state", "LIVE"), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .then(() -> {
                    emitState("A", 1, State.LIVE);
                    emitState("A", 2, State.FILLED);
                })
                .expectNext("UPDATE A 1", "LEAVE A 2")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0169 AC-3. No event for an order that never matched, for one that matched but was beyond the
     * snapshot limit, or for one of an account the subscriber may not see.
     */
    @Test
    void nothingIsSaidAboutRowsNeverSent() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(orderSnapshot(2, snapshotOrder("A", 3L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.eq("state", "LIVE"), A1_ONLY)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT A 3", "SNAPSHOT_END 2")
                .then(() -> {
                    emitState("NEVER-MATCHED", 1, State.NEW, "A1");
                    emitState("BEYOND-LIMIT", 7, State.FILLED, "A1");
                    emitState("OTHER-ACCOUNT", 1, State.LIVE, "A2");
                    emitState("OTHER-ACCOUNT", 2, State.FILLED, "A2");
                    emitState("A", 4, State.FILLED, "A1");
                })
                .expectNext("LEAVE A 4")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0169 AC-4. A sent order that changes while the snapshot is read leaves after SNAPSHOT_END; one
     * that left and came back meanwhile ends shown.
     */
    @Test
    void aRowThatLeavesDuringTheSnapshotReadLeavesAfterIt() {
        Sinks.Empty<Void> snapshotRead = Sinks.empty();
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(heldOrderSnapshot(snapshotRead, snapshotOrder("A", 3L), snapshotOrder("B", 3L),
                        snapshotOrder("C", 5L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.eq("state", "LIVE"), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectSubscription()
                .then(() -> {
                    emitState("A", 4, State.FILLED);
                    emitState("B", 4, State.UNACK);
                    emitState("B", 5, State.LIVE);
                    emitState("C", 5, State.FILLED); // the snapshot already knows this version
                    emitState("D", 1, State.NEW); // never sent
                    snapshotRead.tryEmitEmpty();
                })
                .expectNext("SNAPSHOT A 3", "SNAPSHOT B 3", "SNAPSHOT C 5", "SNAPSHOT_END 3",
                        "LEAVE A 4", "UPDATE B 5")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0173 AC-2. An order created while the snapshot is read is in no page and arrives live, once. */
    @Test
    void anOrderCreatedDuringTheSnapshotArrivesLive() {
        Sinks.Empty<Void> secondPage = Sinks.empty();
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any())).thenReturn(new OmsQueryClient.OrderSnapshot(
                Flux.just(snapshotOrder("B", 1L)).concatWith(secondPage.asMono().thenMany(Flux.just(snapshotOrder("A", 1L)))),
                Mono.just(2L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT B 1")
                .then(() -> {
                    emit("NEW", 1);
                    secondPage.tryEmitEmpty();
                })
                .expectNext("SNAPSHOT A 1", "SNAPSHOT_END 2", "UPDATE NEW 1")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0173 AC-3. A changes to 4 before its page is read and to 5 after it: the page has 4, and 5 follows. */
    @Test
    void changesBeforeAndAfterItsPageAreBothShown() {
        Sinks.Empty<Void> secondPage = Sinks.empty();
        Sinks.Empty<Void> end = Sinks.empty();
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any())).thenReturn(new OmsQueryClient.OrderSnapshot(
                Flux.just(snapshotOrder("B", 1L))
                        .concatWith(secondPage.asMono().thenMany(Flux.just(snapshotOrder("A", 4L))))
                        .concatWith(end.asMono().thenMany(Flux.empty())),
                Mono.just(2L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT B 1")
                .then(() -> {
                    emit("A", 4);
                    secondPage.tryEmitEmpty();
                })
                .expectNext("SNAPSHOT A 4")
                .then(() -> {
                    emit("A", 5);
                    end.tryEmitEmpty();
                })
                .expectNext("SNAPSHOT_END 2", "UPDATE A 5")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0169 AC-5. After a row left, a version older than the leave stays out and a newer one is sent. */
    @Test
    void anOlderVersionDoesNotBringARowBack() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(orderSnapshot(1, snapshotOrder("A", 2L)));
        // LateVersionFilter would drop version 3 before any subscriber sees it; one that forgets lets it pass.
        provider = startProvider(queryClient, new LateVersionFilter(1));

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.eq("state", "LIVE"), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT A 2", "SNAPSHOT_END 1")
                .then(() -> {
                    emitState("A", 4, State.FILLED);
                    emitState("X", 1, State.NEW);
                    emitState("A", 3, State.LIVE);
                    emitState("X", 2, State.NEW);
                    emitState("A", 5, State.LIVE);
                })
                .expectNext("LEAVE A 4", "UPDATE A 5")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0169 AC-2. A bust takes a sent fill out of a filter on the applied ones: order id, exec id and
     * version, no execution. A fill never sent (E2) is not mentioned, and a repeated bust says nothing more.
     */
    @Test
    void aBustedFillLeavesAStatusFilter() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchExecutionSnapshot(any(), anyInt(), any()))
                .thenReturn(executionSnapshot(1, stored("A", "E1", 3L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.eq("status", "APPLIED"), ALL_ACCOUNTS))
                .expectNextCount(2) // the row and SNAPSHOT_END
                .then(() -> {
                    emitFillOfType("A", "E2", 5L, "H");
                    emitFillOfType("A", "E1", 4L, "H");
                    emitFillOfType("A", "E1", 4L, "H");
                })
                .assertNext(event -> {
                    assertEquals("LEAVE", event.getEventType());
                    assertEquals("A", event.getOrderId());
                    assertEquals("E1", event.getExecId());
                    assertEquals(4L, event.getOrderVersion());
                    assertNull(event.getExecution());
                })
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0169 (review). A stored fill whose version is not known (an old row) is as new as can be, as
     * without a filter: its first record, redelivered, does not take the busted fill out.
     */
    @Test
    void aRedeliveredFillDoesNotRemoveOneWithoutAKnownVersion() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchExecutionSnapshot(any(), anyInt(), any())).thenReturn(executionSnapshot(1,
                ExecutionDto.builder().orderId("A").execId("E1").symbol("AAPL").status("BUSTED").build()));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.eq("status", "BUSTED"), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT A/E1 AAPL", "SNAPSHOT_END 1")
                .then(() -> {
                    emitFillOfType("A", "E1", 3L, "F");
                    emitFillOfType("A", "E2", 4L, "H");
                })
                .expectNext("H A/E2 AAPL") // the next event, so nothing was sent about E1
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0169 AC-9. Without a filter a busted fill stays an event of its own. */
    @Test
    void withoutAFilterNoFillLeaves() {
        provider = startProvider(mock(OmsQueryClient.class));

        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.liveOnly(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .then(() -> {
                    emitFillOfType("A", "E1", 3L, "F");
                    emitFillOfType("A", "E1", 4L, "H");
                })
                .expectNext("F A/E1 AAPL", "H A/E1 AAPL")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0169. Changes that do not match take no room in the subscriber's buffer while the snapshot is read. */
    @Test
    void changesOutsideTheFilterDoNotOverflowTheSubscriber() {
        Sinks.Empty<Void> snapshotRead = Sinks.empty();
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(heldOrderSnapshot(snapshotRead, snapshotOrder("A", 1L)));
        provider = startProvider(queryClient);
        ReflectionTestUtils.setField(provider, "maxPendingPerSubscriber", 5);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.eq("state", "LIVE"), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe), 0)
                .expectSubscription()
                .then(() -> {
                    for (int i = 1; i <= 100; i++) {
                        emitState("O-" + i, 1, State.NEW);
                    }
                    snapshotRead.tryEmitEmpty();
                })
                .thenAwait(Duration.ofMillis(200))
                .thenRequest(Long.MAX_VALUE)
                .expectNext("SNAPSHOT A 1", "SNAPSHOT_END 1")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0169 (review). Of the later changes of an order that left, none waits for the subscriber: a slow
     * one with a narrow filter gets the rows and their leave events, and its stream goes on.
     */
    @Test
    void laterChangesOfARowThatLeftDoNotOverflowTheSubscriber() {
        provider = startProvider(mock(OmsQueryClient.class));
        ReflectionTestUtils.setField(provider, "maxPendingPerSubscriber", 10);

        StepVerifier.create(provider.getOrderEventStream(liveOnly("state", "NEW"), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe), 0)
                .expectSubscription()
                .then(() -> {
                    for (int i = 1; i <= 5; i++) {
                        emitState("O-" + i, 1, State.NEW);
                        for (int version = 2; version <= 10; version++) {
                            emitState("O-" + i, version, State.LIVE);
                        }
                    }
                })
                .thenRequest(Long.MAX_VALUE)
                .expectNext("UPDATE O-1 1", "LEAVE O-1 2", "UPDATE O-2 1", "LEAVE O-2 2", "UPDATE O-3 1", "LEAVE O-3 2",
                        "UPDATE O-4 1", "LEAVE O-4 2", "UPDATE O-5 1", "LEAVE O-5 2")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0169, SPEC-0092 AC-7. With a filter too, the matching rows held during the read are bounded and counted. */
    @Test
    void overflowDuringTheSnapshotReadEndsAFilteredStream() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(heldOrderSnapshot(Sinks.empty(), snapshotOrder("A", 1L)));
        provider = startProvider(queryClient);
        ReflectionTestUtils.setField(provider, "maxPendingPerSubscriber", 5);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.eq("state", "LIVE"), ALL_ACCOUNTS))
                .expectSubscription()
                .then(() -> {
                    for (int i = 1; i <= 6; i++) {
                        emitState("O-" + i, 1, State.LIVE);
                    }
                })
                .expectError(IllegalStateException.class)
                .verify(Duration.ofSeconds(5));
        assertEquals(1.0, meters.counter("oms.streaming.subscriber.overflow", "route", "orders.stream").count());
    }

    /** SPEC-0169 AC-9. Without a filter every change is an update, whatever its state. */
    @Test
    void withoutAFilterNoRowLeaves() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        when(queryClient.fetchOrderSnapshot(any(), anyInt(), any()))
                .thenReturn(orderSnapshot(1, snapshotOrder("A", 3L)));
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.withSnapshot(), ALL_ACCOUNTS)
                        .map(KafkaEventStreamProviderTest::describe))
                .expectNext("SNAPSHOT A 3", "SNAPSHOT_END 1")
                .then(() -> {
                    emitState("A", 4, State.FILLED);
                    emitState("A", 5, State.CLOSED);
                })
                .expectNext("UPDATE A 4", "UPDATE A 5")
                .expectNoEvent(Duration.ofMillis(300))
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0170 AC-2. A message has eight decimals and milliseconds; the user types 100 and picks a time in
     * the blotter's format.
     */
    @Test
    void aLiveUpdateWithTheSameQuantityAndTimeIsSent() {
        provider = startProvider(mock(OmsQueryClient.class));
        StreamFilter filter = StreamFilter.and(FilterCondition.eq("orderQty", "100"),
                FilterCondition.eq("transactTime", "2026-12-27T09:30:00.000Z"));
        filter.setIncludeSnapshot(false);

        StepVerifier.create(provider.getOrderEventStream(filter, ALL_ACCOUNTS).map(KafkaEventStreamProviderTest::describe))
                .then(() -> {
                    emitQuantity("A", new BigDecimal("100.00000000"), null, "2026-12-27T09:30:00Z");
                    emitQuantity("B", new BigDecimal("100.00000001"), null, "2026-12-27T09:30:00Z");
                    emitQuantity("C", new BigDecimal("100.00000000"), null, "2026-12-27T09:30:00.001Z");
                    emitQuantity("D", new BigDecimal("100.00000000"), null, "2026-12-27T09:30:00Z");
                })
                .expectNext("UPDATE A 1", "UPDATE D 1")
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /** SPEC-0170 AC-5. The update passes a filter on the cash quantity and carries it. */
    @Test
    void anOrderWithACashQuantityPassesItsFilter() {
        provider = startProvider(mock(OmsQueryClient.class));
        StreamFilter filter = StreamFilter.and(FilterCondition.between("cashOrderQty", "1000", null));
        filter.setIncludeSnapshot(false);

        StepVerifier.create(provider.getOrderEventStream(filter, ALL_ACCOUNTS))
                .then(() -> {
                    emitQuantity("NONE", BigDecimal.TEN, null, null);
                    emitQuantity("LESS", null, new BigDecimal("999.99000000"), null);
                    emitQuantity("CASH", null, new BigDecimal("2500.00000000"), null);
                })
                .assertNext(event -> {
                    assertEquals("UPDATE CASH 1", describe(event));
                    assertEquals(new BigDecimal("2500.00000000"), event.getOrder().getCashOrderQty());
                })
                .thenCancel()
                .verify(Duration.ofSeconds(5));
    }

    /**
     * SPEC-0170 AC-6. A bust is published as H with the order's new quantities, while the fill stays stored
     * as it was: a filter that shows it in the snapshot keeps it, as the row with what the message says.
     */
    @Test
    void aBustedFillStillMatchesItsStoredType() {
        for (FilterCondition condition : java.util.List.of(
                FilterCondition.eq("execType", "FILL"), FilterCondition.eq("cumQty", "10"))) {
            OmsQueryClient queryClient = mock(OmsQueryClient.class);
            when(queryClient.fetchExecutionSnapshot(any(), anyInt(), any()))
                    .thenReturn(executionSnapshot(1, stored("A", "E1", 3L)));
            Sinks.Many<ReceiverRecord<String, byte[]>> records = Sinks.many().unicast().onBackpressureBuffer();
            KafkaEventStreamProvider own = startProvider(queryClient, new LateVersionFilter(100), records);

            StepVerifier.create(own.getExecutionEventStream(StreamFilter.and(condition), ALL_ACCOUNTS))
                    .expectNextCount(2) // the row and SNAPSHOT_END
                    .then(() -> records.tryEmitNext(bustRecord("A", "E1", 4L)))
                    .assertNext(event -> {
                        assertEquals("H", event.getEventType(), "the row, not LEAVE, for " + condition);
                        assertEquals("H", event.getExecution().getExecType());
                        assertEquals(0, BigDecimal.ZERO.compareTo(event.getExecution().getCumQty()));
                    })
                    .thenCancel()
                    .verify(Duration.ofSeconds(5));
            own.shutdown();
        }
    }

    /** SPEC-0170 AC-7. The stream ends with the reason before any row, and oms-core is not asked. */
    @Test
    void aRefusedFilterSendsAndRequestsNothing() {
        OmsQueryClient queryClient = mock(OmsQueryClient.class);
        provider = startProvider(queryClient);

        StepVerifier.create(provider.getOrderEventStream(StreamFilter.and(FilterCondition.like("orderQty", "10")), ALL_ACCOUNTS))
                .expectErrorSatisfies(error -> {
                    assertEquals(FilterRefusedException.class, error.getClass());
                    assertEquals("Filter not accepted: orderQty LIKE \"10\": operator not available for this field",
                            error.getMessage());
                })
                .verify(Duration.ofSeconds(5));
        StepVerifier.create(provider.getExecutionEventStream(StreamFilter.eq("orderVersion", "3"), ALL_ACCOUNTS))
                .expectErrorMessage("Filter not accepted: orderVersion EQ \"3\": not a field that can be filtered")
                .verify(Duration.ofSeconds(5));
        verifyNoInteractions(queryClient);
    }

    /** A live order message with these quantities and this time (SPEC-0170). */
    private void emitQuantity(String orderId, BigDecimal orderQty, BigDecimal cashOrderQty, String transactTime) {
        OrderMessage message = new OrderMessage();
        message.setOrderId(orderId);
        message.setRootOrderId(orderId);
        message.setVersion(1L);
        message.setEventId(901L);
        message.setOrderQty(orderQty);
        message.setCashOrderQty(cashOrderQty);
        message.setTransactTime(transactTime == null ? null : java.time.Instant.parse(transactTime));
        orderRecords.tryEmitNext(new ReceiverRecord<>(
                new ConsumerRecord<>("oms_orders", 0, 1L, orderId, decoder.encode(message)), mock(ReceiverOffset.class)));
    }

    /** The bust of a fill of 10, the order's only one: nothing filled any more (SPEC-0170). */
    private ReceiverRecord<String, byte[]> bustRecord(String orderId, String execId, long orderVersion) {
        Execution bust = new Execution();
        bust.setOrderId(orderId);
        bust.setRootOrderId(orderId);
        bust.setExecId(execId);
        bust.setExecRefId(execId);
        bust.setExecType("H");
        bust.setCumQty(BigDecimal.ZERO);
        bust.setLeavesQty(BigDecimal.TEN);
        bust.setOrderVersion(orderVersion);
        bust.setStored(new StoredExecutionValues("FILL", BigDecimal.TEN, BigDecimal.ZERO, new BigDecimal("50")));
        return new ReceiverRecord<>(new ConsumerRecord<>("oms_executions", 0, orderVersion, orderId, decoder.encode(bust)),
                mock(ReceiverOffset.class));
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
        return startProvider(queryClient, new LateVersionFilter(100));
    }

    private KafkaEventStreamProvider startProvider(OmsQueryClient queryClient, LateVersionFilter lateVersions) {
        return startProvider(queryClient, lateVersions, fillRecords);
    }

    private KafkaEventStreamProvider startProvider(OmsQueryClient queryClient, LateVersionFilter lateVersions,
            Sinks.Many<ReceiverRecord<String, byte[]>> fills) {
        @SuppressWarnings("unchecked")
        KafkaReceiver<String, byte[]> orderReceiver = mock(KafkaReceiver.class);
        @SuppressWarnings("unchecked")
        KafkaReceiver<String, byte[]> executionReceiver = mock(KafkaReceiver.class);
        when(orderReceiver.receive()).thenReturn(orderRecords.asFlux());
        when(executionReceiver.receive()).thenReturn(fills.asFlux());

        KafkaEventStreamProvider started = new KafkaEventStreamProvider(
                orderReceiver,
                executionReceiver,
                decoder,
                new org.omslab.streaming.kafka.errors.RecordErrorPolicy(
                        new org.omslab.kafka.errors.ErrorPolicyProperties("oms-streaming-service",
                                Duration.ofSeconds(1), Duration.ofMillis(50), Duration.ofMillis(200), 2.0),
                        mock(org.omslab.streaming.kafka.errors.StreamingDeadLetterPublisher.class)),
                queryClient,
                new OrderMessageMapper(),
                new ExecutionMessageMapper(),
                new FilterService(),
                meters,
                lateVersions,
                positions);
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

    /** A live execution message of this FIX ExecType: F a fill, H its bust (SPEC-0169). */
    private void emitFillOfType(String orderId, String execId, long orderVersion, String execType) {
        Execution fill = new Execution();
        fill.setOrderId(orderId);
        fill.setRootOrderId(orderId);
        fill.setExecId(execId);
        fill.setSymbol("AAPL");
        fill.setLastQty(BigDecimal.TEN);
        fill.setExecType(execType);
        fill.setOrderVersion(orderVersion);
        fillRecords.tryEmitNext(new ReceiverRecord<>(
                new ConsumerRecord<>("oms_executions", 0, orderVersion, orderId, decoder.encode(fill)),
                mock(ReceiverOffset.class)));
    }

    /** A live order message in this state (SPEC-0169). */
    private void emitState(String orderId, long version, State state) {
        emitState(orderId, version, state, null);
    }

    private void emitState(String orderId, long version, State state, String account) {
        OrderMessage message = new OrderMessage();
        message.setOrderId(orderId);
        message.setRootOrderId(orderId);
        message.setVersion(version);
        message.setEventId(900 + version);
        message.setState(state);
        message.setAccount(account);
        orderRecords.tryEmitNext(new ReceiverRecord<>(
                new ConsumerRecord<>("oms_orders", 0, version, orderId, decoder.encode(message)),
                mock(ReceiverOffset.class)));
    }

    /** A filter on one field, without a snapshot. */
    private static StreamFilter liveOnly(String field, String value) {
        return StreamFilter.builder().includeSnapshot(false)
                .filters(java.util.List.of(org.omslab.streaming.model.FilterCondition.eq(field, value)))
                .build();
    }

    /** A live order message of this account (SPEC-0105). */
    private void emitFor(String orderId, long version, String account) {
        OrderMessage message = new OrderMessage();
        message.setOrderId(orderId);
        message.setRootOrderId(orderId);
        message.setVersion(version);
        message.setEventId(900 + version);
        message.setAccount(account);
        orderRecords.tryEmitNext(new ReceiverRecord<>(
                new ConsumerRecord<>("oms_orders", 0, version, orderId, decoder.encode(message)),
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

    private void emit(String orderId, long version) {
        // The no-arg constructor, not the builder: the builder insists on every field.
        OrderMessage message = new OrderMessage();
        message.setOrderId(orderId);
        message.setRootOrderId(orderId);
        message.setVersion(version);
        message.setEventId(900 + version);
        orderRecords.tryEmitNext(new ReceiverRecord<>(
                new ConsumerRecord<>("oms_orders", 0, version, orderId, decoder.encode(message)),
                mock(ReceiverOffset.class)));
    }

    private static OrderDto snapshotOrder(String orderId, Long version) {
        return OrderDto.builder().id(100L).orderId(orderId).version(version).build();
    }

    private static ExecutionDto stored(String orderId, String execId, long orderVersion) {
        return ExecutionDto.builder().orderId(orderId).execId(execId).symbol("AAPL").orderVersion(orderVersion).build();
    }

    private static String describe(OrderEvent event) {
        if (OrderEvent.SNAPSHOT_END.equals(event.getEventType())) {
            return event.getEventType() + " " + event.getSnapshotTotal();
        }
        return event.getEventType() + " " + event.getOrderId() + " " + event.getVersion();
    }

    private static String describe(ExecutionEvent event) {
        if (OrderEvent.SNAPSHOT_END.equals(event.getEventType())) {
            return event.getEventType() + " " + event.getSnapshotTotal();
        }
        return event.getEventType() + " " + event.getOrderId() + "/" + event.getExecId()
                + (event.getExecution() != null ? " " + event.getExecution().getSymbol() : "");
    }

    private static OmsQueryClient.OrderSnapshot orderSnapshot(long matching, OrderDto... newestFirst) {
        return new OmsQueryClient.OrderSnapshot(Flux.just(newestFirst), Mono.just(matching));
    }

    private static OmsQueryClient.ExecutionSnapshot executionSnapshot(long matching, ExecutionDto... newestFirst) {
        return new OmsQueryClient.ExecutionSnapshot(Flux.just(newestFirst), Mono.just(matching));
    }
}
