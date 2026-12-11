package org.example.streaming.service;

import org.example.streaming.model.ExecutionEvent;
import org.example.streaming.model.OrderEvent;
import org.example.streaming.model.StreamFilter;

import reactor.core.publisher.Flux;

/**
 * The order and execution streams of one subscriber. Every stream is for a {@link Subscriber}: its
 * snapshot is read from oms-core with the subscriber's token, and its live events are limited to the
 * subscriber's entitled accounts (SPEC-0105). There is no unfiltered stream.
 *
 * <p>The only implementation needs Kafka. Inject it through an {@code ObjectProvider}, as
 * {@code TradeBlotterController} does, so that a missing provider fails with a message that says
 * so (SPEC-0119).
 */
public interface EventStreamProvider {

    /**
     * Returns a stream of order events with optional filtering.
     *
     * <p>When filter.includeSnapshot is true, fetches filtered snapshot from
     * OMS Core REST API and merges with real-time filtered Kafka stream. Nothing is cached (SPEC-0071).
     * Uses eventId for deduplication when merging snapshot with live stream.
     *
     * @param filter the stream filter (null for a live-only stream)
     * @param subscriber whose stream it is: its entitlement filters live events, its token reads the snapshot
     * @return Flux of order events
     */
    Flux<OrderEvent> getOrderEventStream(StreamFilter filter, Subscriber subscriber);

    /**
     * Returns a stream of execution events matching the filter (SPEC-0057). With
     * {@code includeSnapshot}, the newest matching executions come first, at most the filter's
     * snapshot limit, then a {@code SNAPSHOT_END} marker with the matching count; without it, only
     * live executions.
     *
     * @param filter the stream filter (null = all executions, live only)
     * @param subscriber whose stream it is: its entitlement filters live events, its token reads the snapshot
     * @return Flux of execution events
     */
    Flux<ExecutionEvent> getExecutionEventStream(StreamFilter filter, Subscriber subscriber);
}
