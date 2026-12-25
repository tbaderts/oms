package org.example.streaming.service;

import org.example.streaming.kafka.AvroRecordDecoder;
import org.example.streaming.kafka.errors.RecordErrorPolicy;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

import org.example.common.model.msg.Execution;
import org.example.common.model.msg.OrderMessage;
import org.example.streaming.client.OmsQueryClient;
import org.example.streaming.mapper.ExecutionMessageMapper;
import org.example.streaming.mapper.OrderMessageMapper;
import org.example.streaming.model.ExecutionDto;
import org.example.streaming.model.ExecutionEvent;
import org.example.streaming.model.OrderDto;
import org.example.streaming.model.OrderEvent;
import org.example.streaming.model.StreamFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import io.micrometer.core.instrument.MeterRegistry;
import reactor.core.Disposable;
import reactor.core.publisher.BufferOverflowStrategy;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.kafka.receiver.KafkaReceiver;

/**
 * Streams orders and executions to RSocket clients without holding any of them (SPEC-0071).
 *
 * <ul>
 *   <li><b>Snapshot:</b> read from oms-core's query API at each subscription that asks for one:
 *       orders from {@code /api/query/search}, executions from {@code /api/query/executions/search}
 *       — what the database holds now. If oms-core cannot answer, the subscription ends with an
 *       error; there is no cached fallback.
 *   <li><b>Live:</b> {@code oms_orders} ({@code OrderMessage}) and {@code oms_executions}
 *       ({@code Execution}, the fill as the venue reported it), each event sent to the subscribers
 *       connected when it arrives. None is kept for later subscribers (SPEC-0092).
 *   <li><b>Snapshot and live together:</b> the live part is attached when the subscription starts,
 *       before the snapshot is read; events arriving during the read are held and follow
 *       {@code SNAPSHOT_END}, within the per-subscriber bound (SPEC-0092).
 *   <li><b>Entitlements (SPEC-0105):</b> each stream is for a {@link Subscriber}. Its snapshot is
 *       read with the subscriber's own token, so oms-core returns only entitled rows; its live events
 *       are limited to the subscriber's entitled accounts by the record's {@code account}. A record
 *       without an account reaches all-accounts subscribers only.
 *   <li><b>Deduplication:</b> per subscription, against the versions its snapshot saw: a live event
 *       at or below them is already shown.
 *   <li><b>Late versions (SPEC-0149):</b> an order message at or below the last version sent for its
 *       order, a redelivery or a late send, goes to no subscriber ({@link LateVersionFilter}). A
 *       redelivered fill is not filtered; the client upserts rows by key.
 * </ul>
 */
@Service
@Slf4j
@ConditionalOnProperty(prefix = "streaming.kafka", name = "enabled", havingValue = "true", matchIfMissing = true)
public class KafkaEventStreamProvider implements EventStreamProvider {

    /** The event type of a snapshot row. */
    private static final String SNAPSHOT = "SNAPSHOT";

    private final KafkaReceiver<String, byte[]> orderMessageReceiver;
    private final KafkaReceiver<String, byte[]> executionReceiver;
    private final AvroRecordDecoder decoder;
    private final RecordErrorPolicy errorPolicy;
    private final OmsQueryClient omsQueryClient;
    private final OrderMessageMapper orderMessageMapper;
    private final ExecutionMessageMapper executionMessageMapper;
    private final FilterService filterService;
    private final MeterRegistry meterRegistry;
    private final LateVersionFilter lateVersions;

    /**
     * The most live events held for one subscriber that is not requesting (SPEC-0057). Past it, that
     * subscriber's stream ends with an error rather than the server buffering without limit.
     */
    @Value("${streaming.subscriber.max-pending:10000}")
    private int maxPendingPerSubscriber = 10_000;

    // Hot sinks broadcasting each live event to the subscribers connected when it arrives, and to no
    // one else: nothing is kept for later subscribers (SPEC-0092; a replay of the last 100 used to
    // resend events of orders since deleted). Each subscriber requests without limit through its own
    // bounded buffer (boundedForSubscriber), so best-effort delivery drops nothing for a connected one.
    private final Sinks.Many<OrderEvent> orderEventSink = Sinks.many().multicast().directBestEffort();
    private final Sinks.Many<ExecutionEvent> executionEventSink = Sinks.many().multicast().directBestEffort();

    private volatile Disposable orderConsumerDisposable;
    private volatile Disposable executionConsumerDisposable;

    public KafkaEventStreamProvider(
            KafkaReceiver<String, byte[]> orderMessageReceiver,
            KafkaReceiver<String, byte[]> executionReceiver,
            AvroRecordDecoder decoder,
            RecordErrorPolicy errorPolicy,
            OmsQueryClient omsQueryClient,
            OrderMessageMapper orderMessageMapper,
            ExecutionMessageMapper executionMessageMapper,
            FilterService filterService,
            MeterRegistry meterRegistry,
            LateVersionFilter lateVersions) {
        this.lateVersions = lateVersions;
        this.orderMessageReceiver = orderMessageReceiver;
        this.executionReceiver = executionReceiver;
        this.decoder = decoder;
        this.errorPolicy = errorPolicy;
        this.omsQueryClient = omsQueryClient;
        this.orderMessageMapper = orderMessageMapper;
        this.executionMessageMapper = executionMessageMapper;
        this.filterService = filterService;
        this.meterRegistry = meterRegistry;
    }

    /**
     * Bounds what one slow subscriber can make the server hold (SPEC-0057): the client requests in
     * batches, and live events it has not requested wait here, up to {@link #maxPendingPerSubscriber}.
     * Past that its stream ends with an error; the snapshot part is pulled on demand and not buffered.
     */
    private <T> Flux<T> boundedForSubscriber(Flux<T> live, String route) {
        return live.onBackpressureBuffer(maxPendingPerSubscriber, overflowing -> {
            log.warn("Subscriber on {} is not keeping up: more than {} events pending, ending its stream",
                    route, maxPendingPerSubscriber);
            meterRegistry.counter("oms.streaming.subscriber.overflow", "route", route).increment();
        }, BufferOverflowStrategy.ERROR);
    }

    @PostConstruct
    public void startConsuming() {
        log.info("Starting Kafka Avro event consumers");
        // Each record goes through the error policy (SPEC-0077): retried for the window if it may
        // succeed, otherwise dead-lettered; acknowledged only then. concatMap keeps the records in order.
        orderConsumerDisposable = consume("order", orderMessageReceiver.receive().concatMap(record -> errorPolicy.process(record, r -> {
            OrderMessage msg = decoder.decode(r.topic(), r.value(), OrderMessage.class);
            log.debug("Received OrderMessage: orderId={}, state={}", msg.getOrderId(), msg.getState());
            OrderEvent event = orderMessageMapper.toOrderEvent(msg, "UPDATE");
            // Asked last, when nothing can fail any more: a retried record must not be late to itself.
            if (lateVersions.isNew(event.getOrderId(), event.getEventId())) {
                orderEventSink.tryEmitNext(event);
            } else {
                log.debug("Dropped a late OrderMessage: orderId={}, eventId={}", event.getOrderId(), event.getEventId());
                meterRegistry.counter("streaming.order.events.dropped", "reason", "late-version").increment();
            }
        })));
        executionConsumerDisposable = consume("execution", executionReceiver.receive().concatMap(record -> errorPolicy.process(record, r -> {
            Execution fill = decoder.decode(r.topic(), r.value(), Execution.class);
            log.debug("Received Execution: orderId={}, execId={}, orderVersion={}",
                    fill.getOrderId(), fill.getExecId(), fill.getOrderVersion());
            String eventType = fill.getExecType() != null ? fill.getExecType() : "NEW";
            executionEventSink.tryEmitNext(
                    ExecutionEvent.fromExecution(executionMessageMapper.toExecutionDto(fill), eventType));
        })));
    }

    /**
     * Subscribes a consumer, re-subscribing with backoff after an error. Record failures are handled by
     * the error policy; what reaches here is the broker connection or a dead letter that could not be
     * written, and the receiver then resumes from the last committed offset.
     */
    private Disposable consume(String name, Flux<?> records) {
        return records
                .doOnError(error -> log.error("Error consuming {} messages", name, error))
                .retryWhen(reactor.util.retry.Retry.backoff(Long.MAX_VALUE, Duration.ofSeconds(1))
                        .maxBackoff(Duration.ofMinutes(5))
                        .jitter(0.5)
                        .doBeforeRetry(signal -> log.warn("Retrying {} consumer after error (attempt {}): {}",
                                name, signal.totalRetries() + 1, signal.failure().getMessage())))
                .subscribe();
    }

    @PreDestroy
    public void shutdown() {
        log.info("Shutting down Kafka event consumers");
        for (Disposable consumer : new Disposable[] {orderConsumerDisposable, executionConsumerDisposable}) {
            if (consumer != null && !consumer.isDisposed()) {
                consumer.dispose();
            }
        }
        orderEventSink.tryEmitComplete();
        executionEventSink.tryEmitComplete();
    }

    @Override
    public Flux<OrderEvent> getOrderEventStream(StreamFilter filter, Subscriber subscriber) {
        log.info("Creating order event stream with filter: {}", filter);
        Predicate<OrderEvent> filterPredicate = filter != null && !filter.isEmpty()
                ? filterService.createOrderEventPredicate(filter)
                : event -> true;
        // Live events only: the snapshot is already entitled by oms-core, and SNAPSHOT_END is not live.
        Predicate<OrderEvent> entitled = event -> subscriber.entitlement().permits(
                event.getOrder() != null ? event.getOrder().getAccount() : null);
        Flux<OrderEvent> liveStream = orderEventSink.asFlux().filter(filterPredicate.and(entitled));

        if (filter == null || !filter.isIncludeSnapshot()) {
            return boundedForSubscriber(liveStream, "orders.stream");
        }

        // Each order's event version in the snapshot. eventId is a per-order sequence: a live event at
        // or below the snapshot's version is already reflected in it, or older (SPEC-0018).
        Map<String, Long> snapshotVersions = new ConcurrentHashMap<>();
        int limit = filter.effectiveSnapshotLimit();
        OmsQueryClient.OrderSnapshot snapshot = omsQueryClient.fetchOrderSnapshot(filter, limit, subscriber.bearerToken());
        Flux<OrderEvent> snapshotStream = snapshot.rows()
                .map(this::convertQueryDtoToOrderDto)
                .doOnNext(order -> {
                    if (order.getEventId() != null) {
                        snapshotVersions.put(order.getOrderId(), order.getEventId());
                    }
                })
                .map(order -> OrderEvent.fromOrder(order, SNAPSHOT))
                .concatWith(snapshot.matching().map(matching -> {
                    log.info("Order snapshot sent: limit={}, matching={}", limit, matching);
                    return OrderEvent.snapshotEnd(matching);
                }));
        // Live is attached now, before the snapshot is read, and its events are held until the snapshot
        // has ended (SPEC-0092). They are judged only then, once every snapshot version is recorded.
        return Flux.mergeSequential(snapshotStream, boundedForSubscriber(liveStream, "orders.stream"))
                .filter(event -> {
                    if (isSnapshotEvent(event.getEventType())) {
                        return true;
                    }
                    Long seen = snapshotVersions.get(event.getOrderId());
                    return seen == null || event.getEventId() == null || event.getEventId() > seen;
                });
    }

    @Override
    public Flux<ExecutionEvent> getExecutionEventStream(StreamFilter filter, Subscriber subscriber) {
        // The filter is applied here, not by the caller, so that it never drops the marker (SPEC-0057).
        Predicate<ExecutionEvent> filterPredicate = filterService.createExecutionEventPredicate(filter);
        Predicate<ExecutionEvent> entitled = event -> subscriber.entitlement().permits(
                event.getExecution() != null ? event.getExecution().getAccount() : null);
        Flux<ExecutionEvent> liveStream = executionEventSink.asFlux().filter(filterPredicate.and(entitled));

        if (filter == null || !filter.isIncludeSnapshot()) {
            return boundedForSubscriber(liveStream, "executions.stream");
        }

        // The version of every fill the snapshot showed: a live event at or below it is not new
        // (SPEC-0057 AC-8). The newest matching fills come from the execution search (SPEC-0071).
        Map<String, Long> snapshotVersions = new ConcurrentHashMap<>();
        int limit = filter.effectiveSnapshotLimit();
        OmsQueryClient.ExecutionSnapshot snapshot = omsQueryClient.fetchExecutionSnapshot(filter, limit, subscriber.bearerToken());
        Flux<ExecutionEvent> snapshotStream = snapshot.rows()
                .doOnNext(exec -> snapshotVersions.put(executionKey(exec),
                        exec.getOrderVersion() != null ? exec.getOrderVersion() : Long.MAX_VALUE))
                .map(exec -> ExecutionEvent.fromExecution(exec, SNAPSHOT))
                .concatWith(snapshot.matching().map(matching -> {
                    log.info("Execution snapshot sent: limit={}, matching={}", limit, matching);
                    return ExecutionEvent.snapshotEnd(matching);
                }));
        // As for orders: live attached first, held until SNAPSHOT_END, judged after it (SPEC-0092).
        return Flux.mergeSequential(snapshotStream, boundedForSubscriber(liveStream, "executions.stream"))
                .filter(event -> {
                    if (isSnapshotEvent(event.getEventType())) {
                        return true;
                    }
                    ExecutionDto execution = event.getExecution();
                    Long seen = execution != null ? snapshotVersions.get(executionKey(execution)) : null;
                    Long version = execution != null ? execution.getOrderVersion() : null;
                    return seen == null || (version != null && version > seen);
                });
    }

    /** The snapshot branch's own events, which the version check never drops. */
    private static boolean isSnapshotEvent(String eventType) {
        return SNAPSHOT.equals(eventType) || OrderEvent.SNAPSHOT_END.equals(eventType);
    }

    /** execId is unique per order only, so a fill is identified by both. */
    private static String executionKey(ExecutionDto execution) {
        return execution.getOrderId() + "/" + execution.getExecId();
    }

    /**
     * Converts the query API's OrderDto to the streaming OrderDto. Its {@code eventVersion} becomes
     * {@code eventId}, the per-order sequence live order messages carry, so the two can be compared.
     */
    private OrderDto convertQueryDtoToOrderDto(org.example.common.model.query.OrderDto queryDto) {
        return OrderDto.builder()
                .eventId(queryDto.getEventVersion())
                // As on live orders, whose sequenceNumber is their eventId (SPEC-0114).
                .sequenceNumber(queryDto.getEventVersion())
                .orderId(queryDto.getOrderId())
                .parentOrderId(queryDto.getParentOrderId())
                .rootOrderId(queryDto.getRootOrderId())
                .clOrdId(queryDto.getClOrdId())
                .account(queryDto.getAccount())
                .symbol(queryDto.getSymbol())
                .side(queryDto.getSide() != null ? queryDto.getSide().getValue() : null)
                .ordType(queryDto.getOrdType() != null ? queryDto.getOrdType().getValue() : null)
                .state(queryDto.getState() != null ? queryDto.getState().getValue() : null)
                .cancelState(queryDto.getCancelState() != null ? queryDto.getCancelState().getValue() : null)
                .orderQty(queryDto.getOrderQty())
                .cumQty(queryDto.getCumQty())
                .leavesQty(queryDto.getLeavesQty())
                .price(queryDto.getPrice())
                .stopPx(queryDto.getStopPx())
                .timeInForce(queryDto.getTimeInForce() != null ? queryDto.getTimeInForce().getValue() : null)
                .securityId(queryDto.getSecurityId())
                .securityType(queryDto.getSecurityType())
                .exDestination(queryDto.getExDestination())
                .text(queryDto.getText())
                .rejectReason(queryDto.getRejectReason())
                .notices(queryDto.getNotices() == null ? java.util.List.of() : queryDto.getNotices().stream()
                        .map(n -> new OrderDto.Notice(
                                n.getType(),
                                n.getSeverity() != null ? n.getSeverity().getValue() : null,
                                n.getText(),
                                n.getTime() != null ? n.getTime().toInstant() : null))
                        .toList())
                .sendingTime(queryDto.getSendingTime() != null ? queryDto.getSendingTime().toInstant() : null)
                .transactTime(queryDto.getTransactTime() != null ? queryDto.getTransactTime().toInstant() : null)
                .expireTime(queryDto.getExpireTime() != null ? queryDto.getExpireTime().toInstant() : null)
                .eventTime(java.time.Instant.now())
                .build();
    }
}
