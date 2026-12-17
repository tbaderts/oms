package org.example.oms.service.sla;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;

import org.example.common.model.Leg;
import org.example.common.model.Order;
import org.example.oms.service.calendar.VenueResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class OrderSlaRecorderTest {

    private static final Instant INGRESS = Instant.parse("2026-09-04T09:30:00.000000Z");
    private static final Instant NOW = Instant.parse("2026-09-04T09:30:00.012000Z");

    private SimpleMeterRegistry registry;
    private OrderSlaRecorder recorder;
    private final MutableClock clock = new MutableClock(NOW);
    private final VenueResolver venues = org.mockito.Mockito.mock(VenueResolver.class);

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        org.mockito.Mockito.when(venues.metricTag(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(invocation -> "XNAS".equals(invocation.getArgument(0)) ? "XNAS"
                        : invocation.getArgument(0) == null ? "XNAS" : "OTHER");
        recorder = new OrderSlaRecorder(registry, clock, venues);
    }

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private Order order() {
        return Order.builder().orderId("ORD-1").exDestination("XNAS").build();
    }

    private Timer timer(String name) {
        return registry.find(name).timer();
    }

    @Nested
    @DisplayName("ingress")
    class Ingress {

        @Test
        void stampsTheSuppliedTimeRatherThanTheClock() {
            Order stamped = recorder.stampReceived(order(), INGRESS);

            assertEquals(INGRESS, stamped.getOrderReceivedTime());
        }

        /**
         * A redelivered command must not be able to reset the start point. If it could, a retry
         * would report a latency measured from its own arrival and every breach would heal itself.
         */
        @Test
        void isWriteOnce() {
            Order already = order().toBuilder().orderReceivedTime(INGRESS).build();

            Order stamped = recorder.stampReceived(already, INGRESS.plusSeconds(5));

            assertEquals(INGRESS, stamped.getOrderReceivedTime());
            assertSame(already, stamped);
        }

        @Test
        void toleratesAnAbsentIngressTime() {
            Order stamped = recorder.stampReceived(order(), null);

            assertNull(stamped.getOrderReceivedTime());
        }
    }

    @Nested
    @DisplayName("checkpoints and their latencies")
    class Checkpoints {

        @Test
        void acknowledgementStampsTheClockAndRecordsTimeToAck() {
            Order received = recorder.stampReceived(order(), INGRESS);

            Order acked = recorder.stampAcknowledged(received);

            assertEquals(NOW, acked.getAckTime());
            Timer timer = timer(OrderSlaRecorder.TIME_TO_ACK);
            assertNotNull(timer);
            assertEquals(1, timer.count());
            assertEquals(12.0, timer.totalTime(TimeUnit.MILLISECONDS), 0.001);
        }

        /** SPEC-0139: the release is stamped; the processing time ends at publication, not here. */
        @Test
        void releaseStampsTheClockAndRecordsNothing() {
            Order received = recorder.stampReceived(order(), INGRESS);

            Order released = recorder.stampReleased(received);

            assertEquals(NOW, released.getMarketSendTime());
            assertNull(timer(OrderSlaRecorder.OMS_PROCESSING_TIME));
        }

        /** SPEC-0139 AC-3: processing time runs from receipt to the broker's ack of the creation. */
        @Test
        void publishedRecordsOmsProcessingTime() {
            recorder.recordPublished("MKT", "XNAS", null, INGRESS, INGRESS.plusMillis(1_250));

            Timer timer = registry.find(OrderSlaRecorder.OMS_PROCESSING_TIME).tag("leg", "MKT").tag("venue", "XNAS").timer();
            assertNotNull(timer);
            assertEquals(1_250.0, timer.totalTime(TimeUnit.MILLISECONDS), 0.001);
        }

        /**
         * SPEC-0139 AC-1: time_to_ack is recorded when the create commits, and measured to the commit:
         * the insert, the event append and the commit are inside it.
         */
        @Test
        void timeToAckIsRecordedAtCommit() {
            TransactionSynchronizationManager.initSynchronization();
            recorder.stampAcknowledged(recorder.stampReceived(order(), INGRESS));
            assertNull(timer(OrderSlaRecorder.TIME_TO_ACK), "nothing before the commit");

            clock.advance(Duration.ofMillis(200));
            TransactionSynchronizationUtils.triggerAfterCommit();

            assertEquals(212.0, timer(OrderSlaRecorder.TIME_TO_ACK).totalTime(TimeUnit.MILLISECONDS), 0.001);
        }

        /** SPEC-0139 AC-2: a create or an ack whose transaction rolls back records nothing. */
        @Test
        void rollbackRecordsNothing() {
            TransactionSynchronizationManager.initSynchronization();
            Order order = order().toBuilder().orderReceivedTime(INGRESS).marketSendTime(INGRESS).build();
            recorder.stampAcknowledged(order);
            recorder.stampMarketAck(order, NOW);

            TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);

            assertNull(timer(OrderSlaRecorder.TIME_TO_ACK));
            assertNull(timer(OrderSlaRecorder.MARKET_ROUND_TRIP));
            assertNull(timer(OrderSlaRecorder.TIME_TO_MARKET));
        }

        /**
         * The market ack is the one checkpoint that ends two different measurements: the round trip
         * we do not control, and the end-to-end number the SLA is actually written against.
         */
        @Test
        void marketAckRecordsBothRoundTripAndTimeToMarket() {
            Instant sent = INGRESS.plus(Duration.ofMillis(4));
            Instant observed = INGRESS.plus(Duration.ofMillis(30));
            Order order =
                    order().toBuilder()
                            .orderReceivedTime(INGRESS)
                            .marketSendTime(sent)
                            .build();

            Order acked = recorder.stampMarketAck(order, observed);

            assertEquals(observed, acked.getMarketAckTime());
            assertEquals(26.0, timer(OrderSlaRecorder.MARKET_ROUND_TRIP)
                    .totalTime(TimeUnit.MILLISECONDS), 0.001);
            assertEquals(30.0, timer(OrderSlaRecorder.TIME_TO_MARKET)
                    .totalTime(TimeUnit.MILLISECONDS), 0.001);
        }

        @Test
        void marketAckFallsBackToTheClockWhenNoObservationIsSupplied() {
            Order order = order().toBuilder().orderReceivedTime(INGRESS).build();

            Order acked = recorder.stampMarketAck(order, null);

            assertEquals(NOW, acked.getMarketAckTime());
        }
    }

    @Nested
    @DisplayName("refusing to invent numbers")
    class Honesty {

        /**
         * Orders that predate this feature have no ingress checkpoint. Recording a duration for them
         * would mean measuring from the epoch, or from nothing — either way an invented value that
         * is indistinguishable from a real one once it is inside the percentiles.
         */
        @Test
        void recordsNothingWhenTheStartCheckpointIsMissing() {
            recorder.stampAcknowledged(order());
            recorder.stampReleased(order());
            recorder.recordPublished("MKT", "XNAS", null, null, NOW);
            recorder.stampMarketAck(order(), NOW);

            assertNull(timer(OrderSlaRecorder.TIME_TO_ACK));
            assertNull(timer(OrderSlaRecorder.OMS_PROCESSING_TIME));
            assertNull(timer(OrderSlaRecorder.MARKET_ROUND_TRIP));
            assertNull(timer(OrderSlaRecorder.TIME_TO_MARKET));
        }

        /** A negative duration can only mean a clock stepped backwards. It is not a fast order. */
        @Test
        void dropsNegativeDurations() {
            Order order = order().toBuilder().orderReceivedTime(NOW.plusSeconds(60)).build();

            recorder.stampAcknowledged(order);

            assertNull(timer(OrderSlaRecorder.TIME_TO_ACK));
        }

        @Test
        void stillStampsTheCheckpointWhenTheLatencyCannotBeMeasured() {
            Order acked = recorder.stampAcknowledged(order());

            assertEquals(NOW, acked.getAckTime());
        }
    }

    @Nested
    @DisplayName("metric tags")
    class Tags {

        /** SPEC-0139 AC-5: the venue tag is the resolved venue, OTHER for a free string; never exDestination. */
        @Test
        void timersAreTaggedWithTheResolvedVenue() {
            recorder.stampAcknowledged(order().toBuilder().orderReceivedTime(INGRESS).leg(Leg.MKT).build());
            recorder.stampAcknowledged(order().toBuilder().orderReceivedTime(INGRESS).exDestination("my-broker-123").build());

            assertEquals(1, registry.find(OrderSlaRecorder.TIME_TO_ACK).tag("leg", "MKT").tag("venue", "XNAS").timer().count());
            assertEquals(1, registry.find(OrderSlaRecorder.TIME_TO_ACK).tag("venue", "OTHER").timer().count());
            assertTrue(registry.getMeters().stream().allMatch(meter -> meter.getId().getTag("exDestination") == null),
                    "no series carries the free exDestination string");
        }

        /**
         * Nothing populates {@code leg} yet. The tag has to degrade to a placeholder rather than
         * blow up, or the SLA metrics would be unavailable until a router exists.
         */
        @Test
        void degradeToAPlaceholderRatherThanFailing() {
            Order order =
                    Order.builder().orderId("ORD-1").orderReceivedTime(INGRESS).build();

            recorder.stampAcknowledged(order);

            Timer timer =
                    registry.find(OrderSlaRecorder.TIME_TO_ACK)
                            .tag("leg", "UNSET")
                            .tag("venue", "XNAS")
                            .timer();
            assertNotNull(timer);
            assertTrue(timer.count() > 0);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
