package org.example.streaming.client;

import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.math.BigDecimal;

import org.example.common.model.query.CancelState;
import org.example.common.model.query.NoticeSeverity;
import org.example.common.model.query.OrdType;
import org.example.common.model.query.OrderDto;
import org.example.common.model.query.OrderNotice;
import org.example.common.model.query.Side;
import org.example.common.model.query.State;
import org.example.streaming.model.ExecutionDto;
import org.example.streaming.model.StreamFilter;
import org.example.common.model.query.TimeInForce;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriBuilder;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;

/**
 * Reactive REST client for OMS Core Query API.
 * 
 * <p>Used to fetch the initial order snapshot when a client subscribes
 * to the streaming service. The snapshot is merged with the real-time
 * Kafka stream to provide a complete view of orders.
 * 
 * <p>Supports dynamic filtering using the same filter format as the
 * streaming API, which maps to Query API parameters.
 *
 * <p>Every request carries the subscriber's own bearer token (SPEC-0105), so oms-core applies the
 * subscriber's account entitlement to the snapshot: rows, paging and the matching count hold only
 * what the subscriber may see. The service has no token of its own.
 */
@Component
@Slf4j
public class OmsQueryClient {

    private static final int DEFAULT_PAGE_SIZE = 500;

    /** Why a snapshot of several pages ends when oms-core is older than this service (SPEC-0173). */
    static final String NO_ID_FILTER = "oms-core does not support reading on by id; deploy it first";

    private final WebClient webClient;

    @Value("${streaming.oms.read-timeout-ms:30000}")
    private int readTimeoutMs;

    @Value("${streaming.oms.connect-timeout-ms:5000}")
    private int connectTimeoutMs;

    public OmsQueryClient(
            ObjectProvider<WebClient.Builder> webClientBuilderProvider,
            @Value("${streaming.oms.base-url}") String baseUrl,
            @Value("${streaming.oms.max-buffer-size-mb:16}") int maxBufferSizeMb) {
        int maxBufferSize = maxBufferSizeMb * 1024 * 1024;
        WebClient.Builder webClientBuilder = webClientBuilderProvider.getIfAvailable(WebClient::builder);
        this.webClient = webClientBuilder
                .baseUrl(baseUrl)
                .codecs(configurer -> configurer
                        .defaultCodecs()
                        .maxInMemorySize(maxBufferSize))
                .build();
        log.info("OMS Query Client initialized with baseUrl: {}, maxBufferSize: {}MB", baseUrl, maxBufferSizeMb);
    }

    /**
     * A bounded order snapshot (SPEC-0057): at most {@code limit} rows, newest first, and the number
     * of orders matching the filter. Both come from one first page, fetched once.
     */
    public record OrderSnapshot(Flux<OrderDto> rows, Mono<Long> matching) {}

    /**
     * Fetches the newest {@code limit} orders matching the filter, newest (highest id) first, and
     * stops paging once the limit is reached. {@code limit} 0 fetches only the count.
     *
     * @param filter optional filter criteria (null = all orders)
     * @param limit the most rows to return, at least 0
     * @param bearerToken the subscriber's access token, sent on every page request (SPEC-0105)
     */
    public OrderSnapshot fetchOrderSnapshot(StreamFilter filter, int limit, String bearerToken) {
        Search<OrderDto> search = new Search<>("/api/query/search", this::toOrderDto,
                filter != null ? filter.toQueryParams() : Map.of(), Math.clamp(limit, 1, DEFAULT_PAGE_SIZE), bearerToken);
        Mono<Page<OrderDto>> firstPage = fetchPage(search, null, 0).cache();
        return new OrderSnapshot(newest(limit, search, firstPage), firstPage.map(Page::matching));
    }

    /**
     * A bounded execution snapshot (SPEC-0071): at most {@code limit} stored fills, newest first, and
     * the number of fills matching the filter, from the execution search (SPEC-0070).
     */
    public record ExecutionSnapshot(Flux<ExecutionDto> rows, Mono<Long> matching) {}

    /**
     * Fetches the newest {@code limit} stored fills matching the filter from
     * {@code GET /api/query/executions/search}, the same way {@link #fetchOrderSnapshot} reads orders:
     * pages of at most {@value #DEFAULT_PAGE_SIZE}, newest (highest id) first, stopping at the limit.
     * The stream filter's conditions are the search's filters. {@code limit} 0 fetches only the count.
     * Every page request carries {@code bearerToken}, the subscriber's access token (SPEC-0105).
     */
    public ExecutionSnapshot fetchExecutionSnapshot(StreamFilter filter, int limit, String bearerToken) {
        Search<ExecutionDto> search = new Search<>("/api/query/executions/search", this::toStoredExecutionDto,
                filter != null ? filter.toQueryParams() : Map.of(), Math.clamp(limit, 1, DEFAULT_PAGE_SIZE), bearerToken);
        Mono<Page<ExecutionDto>> firstPage = fetchPage(search, null, 0).cache();
        return new ExecutionSnapshot(newest(limit, search, firstPage), firstPage.map(Page::matching));
    }

    /** What every request of one snapshot has in common, and how a row of the answer is read. */
    private record Search<T>(String path, Function<JsonNode, T> row, Map<String, List<String>> filterParams,
            int pageSize, String bearerToken) {}

    /**
     * One page of a search: its rows, the ids of its first and last row, how many rows matched that request,
     * and how many rows this page and those before it have.
     */
    private record Page<T>(List<T> rows, Long firstId, Long lastId, long matching, long readSoFar) {}

    private <T> Flux<T> newest(int limit, Search<T> search, Mono<Page<T>> firstPage) {
        if (limit <= 0) {
            return Flux.empty();
        }
        // Each page is asked for as the rows older than the last one read (SPEC-0173). A page number would count
        // from the newest row, and that count shifts when rows enter or leave the result meanwhile.
        return firstPage
                .expand(page -> page.readSoFar() < limit && page.matching() > page.rows().size()
                        ? pageAfter(page, search)
                        : Mono.empty())
                .flatMapIterable(Page::rows)
                .take(limit)
                .doOnSubscribe(s -> log.info("Fetching snapshot from OMS Core {}: limit={}, filter={}",
                        search.path(), limit, search.filterParams()))
                .doOnError(e -> log.error("Error fetching snapshot from OMS Core {}", search.path(), e));
    }

    /** An oms-core that does not know the filter on the id answers with the newest rows again: an error, not an endless read. */
    private <T> Mono<Page<T>> pageAfter(Page<T> read, Search<T> search) {
        if (read.lastId() == null) {
            return Mono.error(new IllegalStateException(NO_ID_FILTER));
        }
        return fetchPage(search, read.lastId(), read.readSoFar()).doOnNext(next -> {
            if (!next.rows().isEmpty() && (next.firstId() == null || next.firstId() >= read.lastId())) {
                throw new IllegalStateException(NO_ID_FILTER);
            }
        });
    }

    /** The newest page of a search, or of its rows older than {@code olderThan}, after {@code readBefore} rows. */
    private <T> Mono<Page<T>> fetchPage(Search<T> search, Long olderThan, long readBefore) {
        return webClient.get()
                .uri(builder -> pageUri(builder, search, olderThan))
                .accept(MediaType.APPLICATION_JSON)
                .headers(headers -> headers.setBearerAuth(search.bearerToken()))
                .retrieve()
                .bodyToMono(JsonNode.class)
                .timeout(Duration.ofMillis(readTimeoutMs))
                .map(root -> {
                    JsonNode content = root.path("content");
                    List<T> rows = new ArrayList<>();
                    content.forEach(node -> rows.add(search.row().apply(node)));
                    Long total = getLong(root.path("page"), "totalElements");
                    return new Page<>(rows, getLong(content.path(0), "id"), getLong(content.path(rows.size() - 1), "id"),
                            total != null ? total : rows.size(), readBefore + rows.size());
                })
                .doOnNext(page -> log.debug("Fetched {} rows older than {} from {} (filters: {})",
                        page.rows().size(), olderThan, search.path(), search.filterParams()));
    }

    /**
     * One page of a search, newest first. The filter's values are URI variables, so that a {@code +},
     * {@code %}, {@code &} or brace arrives as it was typed (SPEC-0170).
     */
    private static URI pageUri(UriBuilder builder, Search<?> search, Long olderThan) {
        builder.path(search.path()).queryParam("page", 0).queryParam("size", search.pageSize()).queryParam("sort", "id,DESC");
        if (olderThan != null) {
            builder.queryParam("id__lt", olderThan);
        }
        List<String> values = new ArrayList<>();
        search.filterParams().forEach((name, given) -> given.forEach(value -> {
            builder.queryParam(name, "{value" + values.size() + "}");
            values.add(value);
        }));
        return builder.build(values.toArray());
    }

    /** One stored fill of the execution search as the streaming ExecutionDto: the execution's own fields. */
    private ExecutionDto toStoredExecutionDto(JsonNode node) {
        Long orderVersion = getLong(node, "orderVersion");
        OffsetDateTime transactTime = getOffsetDateTime(node, "transactTime");
        return ExecutionDto.builder()
                .execId(getText(node, "execId"))
                .orderId(getText(node, "orderId"))
                .rootOrderId(getText(node, "rootOrderId"))
                .symbol(getText(node, "symbol"))
                .securityId(getText(node, "securityId"))
                .lastQty(getBigDecimal(node, "lastQty"))
                .lastPx(getBigDecimal(node, "lastPx"))
                .cumQty(getBigDecimal(node, "cumQty"))
                .leavesQty(getBigDecimal(node, "leavesQty"))
                .avgPx(getBigDecimal(node, "avgPx"))
                .execType(getText(node, "execType"))
                .lastMkt(getText(node, "lastMkt"))
                .lastCapacity(getText(node, "lastCapacity"))
                .status(getText(node, "status"))
                .transactTime(transactTime != null ? transactTime.toInstant() : null)
                .orderVersion(orderVersion)
                .sequenceNumber(orderVersion)
                .eventTime(java.time.Instant.now())
                .build();
    }

    private OrderDto toOrderDto(JsonNode node) {
        return OrderDto.builder()
                .id(getLong(node, "id"))
                // The order's event-log version: live events at or below it are already in the
                // snapshot (SPEC-0018); read since SPEC-0057, it was dropped before.
                .eventVersion(getLong(node, "eventVersion"))
                .orderId(getText(node, "orderId"))
                .parentOrderId(getText(node, "parentOrderId"))
                .rootOrderId(getText(node, "rootOrderId"))
                .clOrdId(getText(node, "clOrdId"))
                .account(getText(node, "account"))
                .symbol(getText(node, "symbol"))
                .side(parseEnum(Side::fromValue, getText(node, "side"), "side"))
                .ordType(parseEnum(OrdType::fromValue, getText(node, "ordType"), "ordType"))
                .state(parseEnum(State::fromValue, getText(node, "state"), "state"))
                .cancelState(parseEnum(CancelState::fromValue, getText(node, "cancelState"), "cancelState"))
                .orderQty(getBigDecimal(node, "orderQty"))
                .cashOrderQty(getBigDecimal(node, "cashOrderQty"))
                .cumQty(getBigDecimal(node, "cumQty"))
                .leavesQty(getBigDecimal(node, "leavesQty"))
                .price(getBigDecimal(node, "price"))
                .stopPx(getBigDecimal(node, "stopPx"))
                .timeInForce(parseEnum(TimeInForce::fromValue, getText(node, "timeInForce"), "timeInForce"))
                .securityId(getText(node, "securityId"))
                .securityType(getText(node, "securityType"))
                .exDestination(getText(node, "exDestination"))
                .text(getText(node, "text"))
                .rejectReason(getText(node, "rejectReason"))
                .notices(toNotices(node.path("notices")))
                .sendingTime(getOffsetDateTime(node, "sendingTime"))
                .transactTime(getOffsetDateTime(node, "transactTime"))
                .expireTime(getOffsetDateTime(node, "expireTime"))
                .build();
    }

    /** The order's notices, in the order sent. What cannot be read of one is left out; the rest of it stays. */
    private List<OrderNotice> toNotices(JsonNode list) {
        List<OrderNotice> notices = new ArrayList<>();
        list.forEach(node -> notices.add(new OrderNotice()
                .type(getText(node, "type"))
                .severity(parseEnum(NoticeSeverity::fromValue, getText(node, "severity"), "severity"))
                .text(getText(node, "text"))
                .time(getOffsetDateTime(node, "time"))));
        return notices;
    }

    private String getText(JsonNode node, String field) {
        JsonNode valueNode = node.path(field);
        if (valueNode.isMissingNode() || valueNode.isNull()) {
            return null;
        }
        return valueNode.asText();
    }

    private Long getLong(JsonNode node, String field) {
        JsonNode valueNode = node.path(field);
        if (valueNode.isMissingNode() || valueNode.isNull()) {
            return null;
        }
        if (valueNode.isNumber()) {
            return valueNode.longValue();
        }
        try {
            return Long.parseLong(valueNode.asText());
        } catch (NumberFormatException e) {
            log.debug("Invalid long value for field {}: {}", field, valueNode.asText());
            return null;
        }
    }

    private BigDecimal getBigDecimal(JsonNode node, String field) {
        JsonNode valueNode = node.path(field);
        if (valueNode.isMissingNode() || valueNode.isNull()) {
            return null;
        }
        if (valueNode.isNumber()) {
            return valueNode.decimalValue();
        }
        try {
            return new BigDecimal(valueNode.asText());
        } catch (NumberFormatException e) {
            log.debug("Invalid decimal value for field {}: {}", field, valueNode.asText());
            return null;
        }
    }

    private OffsetDateTime getOffsetDateTime(JsonNode node, String field) {
        String value = getText(node, field);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException e) {
            log.debug("Invalid datetime value for field {}: {}", field, value);
            return null;
        }
    }

    private <T> T parseEnum(Function<String, T> parser, String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return parser.apply(value);
        } catch (IllegalArgumentException e) {
            log.debug("Invalid enum value for field {}: {}", field, value);
            return null;
        }
    }

    /**
     * Health check for OMS Core connectivity.
     * 
     * @return Mono of true if OMS Core is reachable
     */
    public Mono<Boolean> isHealthy() {
        return webClient.get()
                .uri("/actuator/health")
                .retrieve()
                .toBodilessEntity()
                .map(response -> response.getStatusCode().is2xxSuccessful())
                .timeout(Duration.ofMillis(connectTimeoutMs))
                .onErrorReturn(false);
    }
}
