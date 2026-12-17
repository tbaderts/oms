package org.example.oms.service.sla;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.example.common.model.Order;
import org.example.oms.service.calendar.VenueResolver;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;

/**
 * Stamps the SLA checkpoint timestamps on an order and records the resulting latencies.
 *
 * <p>Both halves live here on purpose. If the stamping and the metering were in separate places they
 * would drift, and a latency number that silently stops matching the timestamp it claims to measure
 * is worse than no number at all.
 *
 * <p><b>Why new fields rather than the existing timestamps.</b> {@code transactTime} (FIX 60) is
 * rewritten on every business event — at creation and again on the LIVE transition — so it is a
 * moving "time of the latest event", not a fixed start point. {@code sendingTime} (FIX 52) is
 * supplied by the counterparty and sits on their clock. Only deltas between two checkpoints below
 * are valid SLA arithmetic; anything measured against a counterparty timestamp is only as good as
 * the clock synchronisation between the two firms.
 *
 * <p><b>Checkpoints</b>, named after the FIX {@code TrdRegTimestamps} model (tag 770) so a future
 * FIX gateway can emit the group directly:
 *
 * <ul>
 *   <li>{@code orderReceivedTime} — 770=2 TimeIn
 *   <li>{@code ackTime} — validation complete, responsibility assumed, client ack emitted
 *   <li>{@code marketSendTime} — 770=3 TimeOut
 *   <li>{@code marketAckTime} — 770=4 BrokerReceipt
 * </ul>
 *
 * <p><b>On {@code leg}.</b> These are stamped on every order rather than being gated on
 * {@link org.example.common.model.Leg}, because nothing in the system populates that column yet —
 * gating on it would stamp nothing. It is carried as a metric tag instead, so the client and market
 * populations separate themselves in Prometheus the moment a router starts setting it, with no
 * change here. In the meantime the four metric names already carry the split that matters
 * operationally: whether a breach was our processing or the broker round trip.
 *
 * <p><b>When they are recorded (SPEC-0139).</b> A latency is recorded only once the transaction that
 * stamped it commits, so a create or an ack that rolls back records nothing:
 *
 * <ul>
 *   <li>{@value #TIME_TO_ACK} runs from receipt to the commit of the create, measured at the commit:
 *       it includes the insert, the event append and the commit. The persisted {@code ackTime} is
 *       stamped earlier, in the pipeline.
 *   <li>{@value #OMS_PROCESSING_TIME} runs from receipt to the broker's acknowledgement of the row
 *       that publishes the order's creation; the outbox relay records it ({@link #recordPublished}).
 *       {@code marketSendTime} is still stamped in the pipeline and records nothing.
 *   <li>{@value #MARKET_ROUND_TRIP} and {@value #TIME_TO_MARKET} keep their values, recorded after
 *       the ack's commit. The round trip starts at {@code marketSendTime}, so it includes the commit
 *       and the time in the outbox.
 * </ul>
 *
 * <p>The tags are {@code leg} and {@code venue}: the order's resolved venue, a configured MIC or
 * {@code OTHER} ({@link VenueResolver#metricTag}), never the free {@code exDestination} string.
 *
 * @see <a href="file:///oms-knowledge-base/capabilities/order-sla-monitoring.md">SLA Measurement</a>
 */
@Component
@RequiredArgsConstructor
public class OrderSlaRecorder {

    /** Client-facing promise: how long until we took responsibility for the order. */
    public static final String TIME_TO_ACK = "oms.order.time_to_ack";

    /** Ours alone: ingress until we released the order downstream. */
    public static final String OMS_PROCESSING_TIME = "oms.order.oms_processing_time";

    /** Not ours: wire time plus whatever the broker or venue took to confirm. */
    public static final String MARKET_ROUND_TRIP = "oms.order.market_round_trip";

    /** The headline number: ingress until the downstream ack came back. */
    public static final String TIME_TO_MARKET = "oms.order.time_to_market";

    private static final String TAG_LEG = "leg";
    private static final String TAG_VENUE = "venue";
    private static final String UNSET = "UNSET";

    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final VenueResolver venues;

    /**
     * Records the moment the order crossed the OMS boundary.
     *
     * <p>The caller supplies the timestamp rather than letting this read the clock, because the
     * boundary is the controller or the Kafka listener — by the time processing reaches here, the
     * work being measured has already started.
     *
     * <p>Write-once. An order that already carries an ingress time is returned untouched, so a
     * replay or a retry cannot overwrite the start point and flatter the numbers.
     */
    public Order stampReceived(Order order, Instant receivedTime) {
        if (order == null || receivedTime == null || order.getOrderReceivedTime() != null) {
            return order;
        }
        return order.toBuilder().orderReceivedTime(receivedTime).build();
    }

    /**
     * Stamps validation complete / responsibility assumed, and records the time-to-ack when the
     * create commits, measured to the commit; a create that rolls back records nothing.
     */
    public Order stampAcknowledged(Order order) {
        if (order == null) {
            return null;
        }
        Instant ackTime = clock.instant();
        Instant received = order.getOrderReceivedTime();
        String leg = legOf(order);
        String venue = venueOf(order.getExDestination(), order.getSecurityExchange());
        afterCommit(() -> record(TIME_TO_ACK, leg, venue, received, clock.instant()));
        return order.toBuilder().ackTime(ackTime).build();
    }

    /**
     * Stamps the decision to release the order downstream. Records nothing: the processing time ends
     * when the order is published ({@link #recordPublished}).
     */
    public Order stampReleased(Order order) {
        if (order == null) {
            return null;
        }
        return order.toBuilder().marketSendTime(clock.instant()).build();
    }

    /**
     * Records {@value #OMS_PROCESSING_TIME}: from the order's receipt to the broker's acknowledgement of
     * the row that published its creation. Called by the outbox relay once its drain committed.
     */
    public void recordPublished(String leg, String exDestination, String securityExchange, Instant received,
            Instant acknowledged) {
        record(OMS_PROCESSING_TIME, leg != null ? leg : UNSET, venueOf(exDestination, securityExchange), received,
                acknowledged);
    }

    /**
     * Records the downstream acknowledgement, and both latencies that end at it.
     *
     * <p>As with the ingress time, the caller supplies the observation: taking the clock here would
     * fold our own database read into a number that is supposed to describe the broker.
     */
    public Order stampMarketAck(Order order, Instant observedTime) {
        if (order == null) {
            return null;
        }
        Instant ackTime = observedTime != null ? observedTime : clock.instant();
        Instant sent = order.getMarketSendTime();
        Instant received = order.getOrderReceivedTime();
        String leg = legOf(order);
        String venue = venueOf(order.getExDestination(), order.getSecurityExchange());
        afterCommit(() -> {
            record(MARKET_ROUND_TRIP, leg, venue, sent, ackTime);
            record(TIME_TO_MARKET, leg, venue, received, ackTime);
        });
        return order.toBuilder().marketAckTime(ackTime).build();
    }

    /**
     * Records one latency, or nothing at all.
     *
     * <p>A missing start point means the order predates this feature or skipped a checkpoint. Both
     * are silent no-ops: a fabricated duration would be indistinguishable from a real one in the
     * percentiles, which is precisely the thing these metrics exist to keep honest. A negative
     * duration is dropped for the same reason — it can only mean a clock stepped backwards.
     */
    private void record(String name, String leg, String venue, Instant start, Instant end) {
        if (start == null || end == null) {
            return;
        }
        Duration elapsed = Duration.between(start, end);
        if (elapsed.isNegative()) {
            return;
        }
        Timer.builder(name)
                .tag(TAG_LEG, leg)
                .tag(TAG_VENUE, venue)
                .register(meterRegistry)
                .record(elapsed);
    }

    private static String legOf(Order order) {
        return order.getLeg() != null ? order.getLeg().name() : UNSET;
    }

    private String venueOf(String exDestination, String securityExchange) {
        return venues.metricTag(exDestination, securityExchange);
    }

    /** Runs {@code action} when the surrounding transaction commits; at once when there is none. */
    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
