package org.example.streaming.controller;

import org.example.streaming.model.ExecutionEvent;
import org.example.streaming.model.OrderEvent;
import org.example.streaming.model.StreamFilter;
import org.example.streaming.security.AccountEntitlement;
import org.example.streaming.service.EventStreamProvider;
import org.example.streaming.service.FilterRefusedException;
import org.example.streaming.service.NotReadingYetException;
import org.example.streaming.service.Subscriber;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;

import io.rsocket.exceptions.CustomRSocketException;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * RSocket controller for Trade Blotter real-time streaming.
 * 
 * <p>Provides bidirectional streaming of order and execution events
 * to the Trade Blotter UI. Supports filtering and backpressure.
 * 
 * <h2>Endpoints</h2>
 * <ul>
 *   <li>{@code orders.stream} - Stream order events with optional filter
 *   <li>{@code executions.stream} - Stream execution events with optional filter
 *   <li>{@code health} - Liveness
 * </ul>
 *
 * <p>Each stream's snapshot is read from oms-core when it is requested; the service holds no
 * orders or executions (SPEC-0071), so {@code blotter.stream}, {@code orders.snapshot} and
 * {@code executions.snapshot}, which served the former cache, are gone.
 *
 * <p>Both streams need the subscriber's bearer token (SPEC-0105, {@code RSocketSecurityConfig}): the
 * snapshot is read from oms-core with that token, and live events are limited to the accounts in its
 * {@code oms_accounts} claim.
 *
 * @see EventStreamProvider
 */
@Controller
@Slf4j
public class TradeBlotterController {

    /**
     * Why startup stops when there is no stream provider (SPEC-0119). The only provider needs Kafka,
     * so {@code KAFKA_ENABLED=false} leaves none unless a test supplies its own.
     */
    static final String NO_PROVIDER = "oms-streaming-service needs Kafka: KAFKA_ENABLED "
            + "(streaming.kafka.enabled) is false, so there is no stream provider. There is no mock mode. "
            + "Set KAFKA_ENABLED=true, or leave it unset.";

    /** The RSocket error code of a refused filter; codes from {@code 0x301} are for applications. */
    static final int REFUSED_FILTER = 0x301;

    private final EventStreamProvider eventStreamProvider;
    private final String accountsClaim;

    /**
     * Takes the provider through an {@link ObjectProvider}, so that a missing one fails with
     * {@link #NO_PROVIDER} rather than Spring's generic missing-bean error (SPEC-0119).
     */
    public TradeBlotterController(ObjectProvider<EventStreamProvider> eventStreamProviders,
            @Value("${streaming.security.entitlements.accounts-claim:oms_accounts}") String accountsClaim) {
        this.eventStreamProvider = eventStreamProviders.getIfAvailable(() -> {
            throw new IllegalStateException(NO_PROVIDER);
        });
        this.accountsClaim = accountsClaim;
    }

    /**
     * Streams order events to the client.
     * 
     * <p>Request-Stream pattern: Client requests, server streams data.
     * 
     * <p>When a filter is provided, it is applied to:
     * <ol>
     *   <li>REST API query to fetch initial snapshot from OMS Core</li>
     *   <li>Real-time Kafka stream filtering</li>
     * </ol>
     * 
     * <p>Deduplication is performed using eventId when merging snapshot with live stream.
     * 
     * @param filter optional filter criteria matching Query API format
     * @return Flux of order events
     */
    @MessageMapping("orders.stream")
    public Flux<OrderEvent> streamOrders(@Payload(required = false) StreamFilter filter) {
        return currentToken().flatMapMany(jwt -> streamOrders(filter, jwt));
    }

    private Flux<OrderEvent> streamOrders(StreamFilter filter, Jwt jwt) {
        Subscriber subscriber = subscriber(jwt);
        log.info("Client subscribed to orders stream: principal={}, accounts={}, filter: {}, isEmpty: {}, includeSnapshot: {}",
                principal(jwt), subscriber.entitlement().size(),
                filter, 
                filter != null ? filter.isEmpty() : "null",
                filter != null ? filter.isIncludeSnapshot() : "null");
        
        // Use filter with snapshot by default if none provided
        StreamFilter effectiveFilter = filter != null 
                ? filter 
                : StreamFilter.withSnapshot();
        
        log.info("Using effective filter: {}, isEmpty: {}, includeSnapshot: {}", 
                effectiveFilter, effectiveFilter.isEmpty(), effectiveFilter.isIncludeSnapshot());
        
        return eventStreamProvider.getOrderEventStream(effectiveFilter, subscriber)
                .doOnSubscribe(sub -> log.debug("Orders stream subscription started"))
                .doOnCancel(() -> log.debug("Orders stream subscription cancelled"))
                .doOnError(error -> logFailure("orders", jwt, error));
    }

    /**
     * Streams execution events to the client.
     * 
     * @param filter optional filter criteria
     * @return Flux of execution events
     */
    @MessageMapping("executions.stream")
    public Flux<ExecutionEvent> streamExecutions(@Payload(required = false) StreamFilter filter) {
        return currentToken().flatMapMany(jwt -> streamExecutions(filter, jwt));
    }

    private Flux<ExecutionEvent> streamExecutions(StreamFilter filter, Jwt jwt) {
        Subscriber subscriber = subscriber(jwt);
        log.info("Client subscribed to executions stream: principal={}, accounts={}, filter: {}",
                principal(jwt), subscriber.entitlement().size(), filter);

        // As for orders: a snapshot unless the client asks for none, filtered inside the provider so
        // that the SNAPSHOT_END marker is not dropped (SPEC-0057).
        StreamFilter effectiveFilter = filter != null ? filter : StreamFilter.withSnapshot();
        return eventStreamProvider.getExecutionEventStream(effectiveFilter, subscriber)
                .doOnSubscribe(sub -> log.debug("Executions stream subscription started"))
                .doOnCancel(() -> log.debug("Executions stream subscription cancelled"))
                .doOnError(error -> logFailure("executions", jwt, error));
    }

    /**
     * One line for a refused filter, the client's mistake (SPEC-0170), and for a subscription during the start,
     * nobody's (SPEC-0176).
     */
    private static void logFailure(String stream, Jwt jwt, Throwable error) {
        if (error instanceof FilterRefusedException || error instanceof NotReadingYetException) {
            log.warn("Refused {} stream: principal={}: {}", stream, principal(jwt), error.getMessage());
        } else {
            log.error("Error in {} stream", stream, error);
        }
    }

    /**
     * Passes a refusal on to the client: its text, and a code of its own, so that a client can tell it from a
     * failure that is worth another try (SPEC-0174). Without a handler, Spring would log it a second time, as
     * an error with its stack trace (SPEC-0170).
     */
    @MessageExceptionHandler
    public Mono<String> refused(FilterRefusedException error) {
        return Mono.error(new CustomRSocketException(REFUSED_FILTER, error.getMessage()));
    }

    /** Passed on as it is, without the code of a refusal, so that the client tries again (SPEC-0174, SPEC-0176). */
    @MessageExceptionHandler
    public Mono<String> starting(NotReadingYetException error) {
        return Mono.error(error);
    }

    /**
     * Health check endpoint.
     * 
     * @return status message
     */
    @MessageMapping("health")
    public Mono<String> health() {
        return Mono.just("OK");
    }

    /**
     * The request's validated token, which RSocket security put in the reactive security context
     * before the handler ran ({@code RSocketSecurityConfig}). Without one (the routes are
     * authenticated, so only if the configuration were changed) the stream fails: never a stream for
     * no one in particular.
     */
    private static Mono<Jwt> currentToken() {
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(authentication -> authentication.getPrincipal() instanceof Jwt)
                .map(authentication -> (Jwt) authentication.getPrincipal())
                .switchIfEmpty(Mono.error(() -> new org.springframework.security.access.AccessDeniedException(
                        "A stream needs an authenticated subscriber")));
    }

    /** The subscriber of a validated token: its entitlement and the token to read the snapshot with. */
    private Subscriber subscriber(Jwt jwt) {
        return new Subscriber(AccountEntitlement.from(jwt, accountsClaim), jwt != null ? jwt.getTokenValue() : null);
    }

    /** For logs: preferred_username, else sub. */
    private static String principal(Jwt jwt) {
        if (jwt == null) {
            return null;
        }
        String name = jwt.getClaimAsString("preferred_username");
        return name != null ? name : jwt.getSubject();
    }
}
