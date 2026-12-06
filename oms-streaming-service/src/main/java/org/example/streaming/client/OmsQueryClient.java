package org.example.streaming.client;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.math.BigDecimal;

import org.example.common.model.query.CancelState;
import org.example.common.model.query.OrdType;
import org.example.common.model.query.OrderDto;
import org.example.common.model.query.PageMetadata;
import org.example.common.model.query.PagedOrderDto;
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
 * <h2>Usage</h2>
 * <pre>{@code
 * // Fetch all orders
 * omsQueryClient.fetchAllOrders()
 *     .doOnNext(order -> log.debug("Fetched order: {}", order.getOrderId()))
 *     .subscribe();
 * 
 * // Fetch with filter
 * StreamFilter filter = StreamFilter.and(
 *     FilterCondition.eq("symbol", "INTC"),
 *     FilterCondition.eq("side", "BUY")
 * );
 * omsQueryClient.fetchOrdersWithFilter(filter)
 *     .subscribe();
 * }</pre>
 */
@Component
@Slf4j
public class OmsQueryClient {

    private static final int DEFAULT_PAGE_SIZE = 500;

    private final WebClient webClient;

    @Value("${streaming.oms.read-timeout-ms:30000}")
    private int readTimeoutMs;

    @Value("${streaming.oms.connect-timeout-ms:5000}")
    private int connectTimeoutMs;

    public OmsQueryClient(
            ObjectProvider<WebClient.Builder> webClientBuilderProvider,
            @Value("${streaming.oms.base-url}") String baseUrl,
            @Value("${streaming.oms.max-buffer-size-mb:16}") int maxBufferSizeMb,
            ClientCredentialsTokenProvider tokens) {
        int maxBufferSize = maxBufferSizeMb * 1024 * 1024;
        WebClient.Builder webClientBuilder = webClientBuilderProvider.getIfAvailable(WebClient::builder);
        this.webClient = webClientBuilder
                .baseUrl(baseUrl)
                // oms-core's query API needs a bearer token (SPEC-0097).
                .filter(new BearerTokenExchangeFilter(tokens))
                .codecs(configurer -> configurer
                        .defaultCodecs()
                        .maxInMemorySize(maxBufferSize))
                .build();
        log.info("OMS Query Client initialized with baseUrl: {}, maxBufferSize: {}MB", baseUrl, maxBufferSizeMb);
    }

    /**
     * Fetches all orders from OMS Core Query API.
     * 
     * <p>Uses pagination to retrieve all orders efficiently. Continues fetching
     * until all pages are retrieved.
     * 
     * @return Flux of OrderDto representing all orders
     */
    public Flux<OrderDto> fetchAllOrders() {
        return fetchOrdersWithFilter(null);
    }

    /**
     * Fetches orders matching the specified filter from OMS Core Query API.
     * 
     * <p>Converts StreamFilter to Query API parameters and uses pagination
     * to retrieve all matching orders.
     * 
     * @param filter optional filter criteria (null = fetch all)
     * @return Flux of OrderDto matching the filter
     */
    public Flux<OrderDto> fetchOrdersWithFilter(StreamFilter filter) {
        Map<String, String> filterParams = filter != null ? filter.toQueryParams() : Map.of();
        
        log.info("fetchOrdersWithFilter called with filter: {}, params: {}", filter, filterParams);
        
        return fetchOrdersPage(0, DEFAULT_PAGE_SIZE, filterParams)
                .expand(pagedResult -> {
                    log.info("Expanding page: currentPage={}, totalPages={}, contentSize={}", 
                            pagedResult.getPage() != null ? pagedResult.getPage().getNumber() : "null",
                            pagedResult.getPage() != null ? pagedResult.getPage().getTotalPages() : "null",
                            pagedResult.getContent() != null ? pagedResult.getContent().size() : 0);
                    if (pagedResult.getPage() != null && 
                        pagedResult.getPage().getNumber() < pagedResult.getPage().getTotalPages() - 1) {
                        return fetchOrdersPage(pagedResult.getPage().getNumber() + 1, DEFAULT_PAGE_SIZE, filterParams);
                    }
                    return Mono.empty();
                })
                .flatMapIterable(PagedOrderDto::getContent)
                .doOnSubscribe(s -> log.info("Starting to fetch orders from OMS Core with filter: {}", filterParams))
                .doOnComplete(() -> log.info("Completed fetching orders from OMS Core"))
                .doOnError(e -> log.error("Error fetching orders from OMS Core", e));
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
     */
    public OrderSnapshot fetchOrderSnapshot(StreamFilter filter, int limit) {
        Map<String, String> filterParams = filter != null ? filter.toQueryParams() : Map.of();
        int pageSize = Math.clamp(limit, 1, DEFAULT_PAGE_SIZE);
        Mono<PagedOrderDto> firstPage = fetchOrdersPage(0, pageSize, filterParams).cache();
        Mono<Long> matching = firstPage.map(OmsQueryClient::matchingOf);
        if (limit <= 0) {
            return new OrderSnapshot(Flux.empty(), matching);
        }
        Flux<OrderDto> rows = firstPage
                .expand(paged -> {
                    PageMetadata page = paged.getPage();
                    if (page == null) {
                        return Mono.empty();
                    }
                    boolean morePages = page.getNumber() < page.getTotalPages() - 1;
                    boolean belowLimit = (long) (page.getNumber() + 1) * pageSize < limit;
                    return morePages && belowLimit
                            ? fetchOrdersPage(page.getNumber() + 1, pageSize, filterParams)
                            : Mono.empty();
                })
                .flatMapIterable(PagedOrderDto::getContent)
                .take(limit)
                .doOnSubscribe(s -> log.info("Fetching order snapshot from OMS Core: limit={}, filter={}",
                        limit, filterParams))
                .doOnError(e -> log.error("Error fetching order snapshot from OMS Core", e));
        return new OrderSnapshot(rows, matching);
    }

    private static long matchingOf(PagedOrderDto paged) {
        if (paged.getPage() != null && paged.getPage().getTotalElements() != null) {
            return paged.getPage().getTotalElements();
        }
        return paged.getContent() != null ? paged.getContent().size() : 0;
    }

    /**
     * Fetches orders with a specific filter (legacy method - kept for compatibility).
     * 
     * @param symbol optional symbol filter
     * @param side optional side filter (BUY, SELL)
     * @param state optional state filter
     * @return Flux of OrderDto matching the filter
     */
    public Flux<OrderDto> fetchOrders(String symbol, String side, String state) {
        Map<String, String> filterParams = new java.util.HashMap<>();
        if (symbol != null && !symbol.isEmpty()) {
            filterParams.put("symbol", symbol);
        }
        if (side != null && !side.isEmpty()) {
            filterParams.put("side", side);
        }
        if (state != null && !state.isEmpty()) {
            filterParams.put("state", state);
        }
        
        return fetchOrdersPage(0, DEFAULT_PAGE_SIZE, filterParams)
                .expand(pagedResult -> {
                    if (pagedResult.getPage() != null && 
                        pagedResult.getPage().getNumber() < pagedResult.getPage().getTotalPages() - 1) {
                        return fetchOrdersPage(pagedResult.getPage().getNumber() + 1, DEFAULT_PAGE_SIZE, filterParams);
                    }
                    return Mono.empty();
                })
                .flatMapIterable(PagedOrderDto::getContent);
    }

    /**
     * A bounded execution snapshot (SPEC-0071): at most {@code limit} stored fills, newest first, and
     * the number of fills matching the filter, from the execution search (SPEC-0070).
     */
    public record ExecutionSnapshot(Flux<ExecutionDto> rows, Mono<Long> matching) {}

    /** One page of the execution search. */
    private record ExecutionPage(List<ExecutionDto> rows, long totalElements, int number, int totalPages) {}

    /**
     * Fetches the newest {@code limit} stored fills matching the filter from
     * {@code GET /api/query/executions/search}, the same way {@link #fetchOrderSnapshot} reads orders:
     * pages of at most {@value #DEFAULT_PAGE_SIZE}, newest (highest id) first, stopping at the limit.
     * The stream filter's conditions are the search's filters. {@code limit} 0 fetches only the count.
     */
    public ExecutionSnapshot fetchExecutionSnapshot(StreamFilter filter, int limit) {
        Map<String, String> filterParams = filter != null ? filter.toQueryParams() : Map.of();
        int pageSize = Math.clamp(limit, 1, DEFAULT_PAGE_SIZE);
        Mono<ExecutionPage> firstPage = fetchExecutionsPage(0, pageSize, filterParams).cache();
        Mono<Long> matching = firstPage.map(ExecutionPage::totalElements);
        if (limit <= 0) {
            return new ExecutionSnapshot(Flux.empty(), matching);
        }
        Flux<ExecutionDto> rows = firstPage
                .expand(page -> {
                    boolean morePages = page.number() < page.totalPages() - 1;
                    boolean belowLimit = (long) (page.number() + 1) * pageSize < limit;
                    return morePages && belowLimit
                            ? fetchExecutionsPage(page.number() + 1, pageSize, filterParams)
                            : Mono.empty();
                })
                .flatMapIterable(ExecutionPage::rows)
                .take(limit)
                .doOnSubscribe(s -> log.info("Fetching execution snapshot from OMS Core: limit={}, filter={}",
                        limit, filterParams))
                .doOnError(e -> log.error("Error fetching execution snapshot from OMS Core", e));
        return new ExecutionSnapshot(rows, matching);
    }

    private Mono<ExecutionPage> fetchExecutionsPage(int page, int size, Map<String, String> filterParams) {
        return webClient.get()
                .uri(uriBuilder -> {
                    UriBuilder builder = uriBuilder
                            .path("/api/query/executions/search")
                            .queryParam("page", page)
                            .queryParam("size", size)
                            .queryParam("sort", "id,DESC");
                    filterParams.forEach(builder::queryParam);
                    return builder.build();
                })
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .bodyToMono(JsonNode.class)
                .timeout(Duration.ofMillis(readTimeoutMs))
                .map(root -> {
                    List<ExecutionDto> rows = new ArrayList<>();
                    root.path("content").forEach(node -> rows.add(toStoredExecutionDto(node)));
                    JsonNode pageNode = root.path("page");
                    Integer total = getInt(pageNode, "totalElements");
                    Integer number = getInt(pageNode, "number");
                    Integer totalPages = getInt(pageNode, "totalPages");
                    return new ExecutionPage(rows, total != null ? total : rows.size(),
                            number != null ? number : page, totalPages != null ? totalPages : 1);
                });
    }

    /** One stored fill of the execution search as the streaming ExecutionDto: the execution's own fields. */
    private ExecutionDto toStoredExecutionDto(JsonNode node) {
        Long orderVersion = getLong(node, "orderVersion");
        OffsetDateTime transactTime = getOffsetDateTime(node, "transactTime");
        return ExecutionDto.builder()
                .execId(getText(node, "execId"))
                .orderId(getText(node, "orderId"))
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

    /**
     * Fetches a single page of orders with dynamic filter parameters.
     */
    private Mono<PagedOrderDto> fetchOrdersPage(int page, int size, Map<String, String> filterParams) {
        return webClient.get()
                .uri(uriBuilder -> {
                    UriBuilder builder = uriBuilder
                            .path("/api/query/search")
                            .queryParam("page", page)
                            .queryParam("size", size)
                            .queryParam("sort", "id,DESC");
                    
                    // Add dynamic filter parameters
                    filterParams.forEach(builder::queryParam);
                    
                    return builder.build();
                })
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .bodyToMono(JsonNode.class)
                .map(this::toPagedOrderDto)
                .timeout(Duration.ofMillis(readTimeoutMs))
                .doOnNext(result -> log.debug("Fetched page {} with {} orders (filters: {})", 
                        page, result.getContent() != null ? result.getContent().size() : 0, filterParams))
                .doOnError(e -> log.error("Error fetching orders page {}: {}", page, e.getMessage()));
    }

    private PagedOrderDto toPagedOrderDto(JsonNode root) {
        List<OrderDto> content = new ArrayList<>();
        JsonNode contentNode = root.path("content");
        if (contentNode.isArray()) {
            contentNode.forEach(orderNode -> content.add(toOrderDto(orderNode)));
        }

        JsonNode pageNode = root.path("page");
        PageMetadata page = null;
        if (pageNode != null && !pageNode.isMissingNode() && !pageNode.isNull()) {
            page = PageMetadata.builder()
                    .size(getInt(pageNode, "size"))
                    .totalElements(getInt(pageNode, "totalElements"))
                    .totalPages(getInt(pageNode, "totalPages"))
                    .number(getInt(pageNode, "number"))
                    .build();
        }

        return PagedOrderDto.builder()
                .content(content)
                .page(page)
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
                .cumQty(getBigDecimal(node, "cumQty"))
                .leavesQty(getBigDecimal(node, "leavesQty"))
                .price(getBigDecimal(node, "price"))
                .stopPx(getBigDecimal(node, "stopPx"))
                .timeInForce(parseEnum(TimeInForce::fromValue, getText(node, "timeInForce"), "timeInForce"))
                .securityId(getText(node, "securityId"))
                .securityType(getText(node, "securityType"))
                .exDestination(getText(node, "exDestination"))
                .text(getText(node, "text"))
                .sendingTime(getOffsetDateTime(node, "sendingTime"))
                .transactTime(getOffsetDateTime(node, "transactTime"))
                .expireTime(getOffsetDateTime(node, "expireTime"))
                .build();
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

    private Integer getInt(JsonNode node, String field) {
        JsonNode valueNode = node.path(field);
        if (valueNode.isMissingNode() || valueNode.isNull()) {
            return null;
        }
        if (valueNode.isNumber()) {
            return valueNode.intValue();
        }
        try {
            return Integer.parseInt(valueNode.asText());
        } catch (NumberFormatException e) {
            log.debug("Invalid integer value for field {}: {}", field, valueNode.asText());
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

    private <T> T parseEnum(java.util.function.Function<String, T> parser, String value, String field) {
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
