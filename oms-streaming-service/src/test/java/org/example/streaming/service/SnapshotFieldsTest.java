package org.example.streaming.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.example.common.model.msg.NoticeSeverity;
import org.example.common.model.msg.OrderMessage;
import org.example.common.model.msg.OrderNotice;
import org.example.common.model.query.CancelState;
import org.example.common.model.query.ExecutionDto;
import org.example.common.model.query.ExecutionStatus;
import org.example.common.model.query.OrdType;
import org.example.common.model.query.OrderDto;
import org.example.common.model.query.PageMetadata;
import org.example.common.model.query.PagedExecutionDto;
import org.example.common.model.query.PagedOrderDto;
import org.example.common.model.query.SecurityIdSource;
import org.example.common.model.query.Side;
import org.example.common.model.query.State;
import org.example.common.model.query.TimeInForce;
import org.example.kafka.errors.ErrorPolicyProperties;
import org.example.streaming.client.OmsQueryClient;
import org.example.streaming.kafka.LivePositions;
import org.example.streaming.kafka.errors.RecordErrorPolicy;
import org.example.streaming.kafka.errors.StreamingDeadLetterPublisher;
import org.example.streaming.mapper.ExecutionMessageMapper;
import org.example.streaming.mapper.OrderMessageMapper;
import org.example.streaming.model.OrderEvent;
import org.example.streaming.model.StreamFilter;
import org.example.streaming.security.AccountEntitlement;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.kafka.receiver.KafkaReceiver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0172: what oms-core's search answers reaches the client. The whole way of a snapshot row is under
 * test, from the text of the response through the real {@link OmsQueryClient} and the real provider to
 * the event as JSON. A test that starts with a mocked client cannot see a field that the client drops.
 */
class SnapshotFieldsTest {

    /** What the blotters can show in live mode; read from the repository checkout, as in StreamedFieldsTest. */
    private static final Path LIST = Path.of("..", "oms-ui", "frontend", "src", "config", "streamedFields.json");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final PageMetadata ONE_ROW = PageMetadata.builder().size(500).number(0).totalElements(1).totalPages(1).build();

    // AC-1
    @Test
    void aRejectedOrderHasItsReason() {
        JsonNode order = snapshotOf("""
                {"id":1,"orderId":"ORD-1","eventVersion":2,"state":"REJ","rejectReason":"Unknown symbol ZZZZ"}""");

        assertEquals("Unknown symbol ZZZZ", order.path("rejectReason").asString());
    }

    // AC-2: oms-core answers with the time as stored; a live message has milliseconds.
    @Test
    void theNoticesEqualThoseOfALiveEvent() {
        JsonNode order = snapshotOf("""
                {"id":1,"orderId":"ORD-1","eventVersion":3,"notices":[
                  {"type":"VENUE_REJECT","severity":"ERROR","text":"Unknown symbol ZZZZ","time":"2026-12-27T09:30:00.123456Z"},
                  {"type":"EXPIRY","severity":"INFO","text":"Expired at the end of the day","time":"2026-12-27T16:30:00Z"}]}""");

        OrderMessage live = new OrderMessage();
        live.setOrderId("ORD-1");
        live.setNotices(List.of(
                new OrderNotice("VENUE_REJECT", NoticeSeverity.ERROR, "Unknown symbol ZZZZ", Instant.parse("2026-12-27T09:30:00.123Z")),
                new OrderNotice("EXPIRY", NoticeSeverity.INFO, "Expired at the end of the day", Instant.parse("2026-12-27T16:30:00Z"))));
        JsonNode liveNotices = JSON.valueToTree(new OrderMessageMapper().toOrderDto(live)).path("notices");

        assertEquals(2, liveNotices.size());
        assertEquals(liveNotices, order.path("notices"));
    }

    // AC-3
    @Test
    void anOrderWithoutThemHasNone() {
        for (String row : List.of("{\"id\":1,\"orderId\":\"ORD-1\",\"notices\":[]}", "{\"id\":1,\"orderId\":\"ORD-1\"}",
                "{\"id\":1,\"orderId\":\"ORD-1\",\"notices\":null,\"rejectReason\":null}")) {
            JsonNode order = snapshotOf(row);

            assertTrue(order.path("rejectReason").isNull(), order.toString());
            assertTrue(order.path("notices").isArray() && order.path("notices").isEmpty(), order.toString());
        }
    }

    // AC-4: snapshotOf also checks that SNAPSHOT_END follows.
    @Test
    void aNoticeThatCannotBeReadFullyKeepsItsText() {
        JsonNode notices = snapshotOf("""
                {"id":1,"orderId":"ORD-1","notices":[
                  {"type":"HALT","severity":"CRITICAL","text":"Trading halted","time":"2026-12-27T09:30:00Z"},
                  {"type":"EXPIRY","severity":"INFO","text":"Expired"},
                  {"type":"EXPIRY","severity":"INFO","text":"Expired again","time":"yesterday"}]}""").path("notices");

        assertEquals(List.of("Trading halted", "Expired", "Expired again"),
                notices.valueStream().map(notice -> notice.path("text").asString()).toList());
        assertTrue(notices.get(0).path("severity").isNull());
        assertEquals("2026-12-27T09:30:00Z", notices.get(0).path("time").asString());
        assertEquals("INFO", notices.get(1).path("severity").asString());
        assertTrue(notices.get(1).path("time").isNull());
        assertTrue(notices.get(2).path("time").isNull());
    }

    // AC-5
    @Test
    void everyListedOrderFieldHasTheResponsesValue() throws Exception {
        String response = JSON.writeValueAsString(PagedOrderDto.builder().content(List.of(fullOrder())).page(ONE_ROW).build());

        assertListedFields("Order", response, orderEvents(response).get(0).path("order"));
    }

    // AC-5
    @Test
    void everyListedExecutionFieldHasTheResponsesValue() throws Exception {
        String response = JSON.writeValueAsString(PagedExecutionDto.builder().content(List.of(fullExecution())).page(ONE_ROW).build());

        JsonNode event = JSON.valueToTree(providerOver(response)
                .getExecutionEventStream(StreamFilter.withSnapshot(), EVERYONE).blockFirst(Duration.ofSeconds(10)));
        assertListedFields("Execution", response, event.path("execution"));
    }

    /** Each field that oms-ui's list names has a value in the response, and the same one in the event. */
    private static void assertListedFields(String type, String response, JsonNode sent) throws Exception {
        JsonNode listed = JSON.readTree(Files.readString(LIST)).path(type);
        assertTrue(listed.isArray() && !listed.isEmpty(), type + " list present");
        JsonNode row = JSON.readTree(response).path("content").get(0);
        List<String> wrong = new ArrayList<>();
        for (JsonNode name : listed) {
            String field = name.asString();
            assertTrue(row.hasNonNull(field), field + " is listed in " + LIST + ": give it a value in the row of this test");
            if (!comparable(row.get(field)).equals(comparable(sent.path(field)))) {
                wrong.add(field + ": " + row.get(field) + " arrives as " + sent.path(field));
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** Numbers by value, times as instants (that of a notice in milliseconds), anything else as it is. */
    private static Object comparable(JsonNode value) {
        if (value.isNumber()) {
            return value.decimalValue().stripTrailingZeros();
        }
        if (value.isArray()) {
            return value.valueStream().map(notice -> notice.propertyStream().collect(Collectors.toMap(
                    Map.Entry::getKey, entry -> entry.getKey().equals("time")
                            ? Instant.parse(entry.getValue().asString()).truncatedTo(ChronoUnit.MILLIS)
                            : comparable(entry.getValue())))).toList();
        }
        try {
            return Instant.parse(value.asString());
        } catch (DateTimeParseException text) {
            return value.asString();
        }
    }

    /** An order of the search with a value in every field, made with the contract's own model. */
    private static OrderDto fullOrder() {
        return OrderDto.builder()
                .id(41L).orderId("ORD-2").parentOrderId("ORD-1").rootOrderId("ORD-0")
                .tx("NEW").txNr(7L).eventVersion(7L).sessionId("SESSION-1").clOrdId("CL-2")
                .sendingTime(OffsetDateTime.parse("2026-12-27T09:29:58.250Z"))
                .account("ACC-1").origClOrdId("CL-1").execInst("NOT_HELD").handlInst("AUTOMATED_EXECUTION_NO_INTERVENTION")
                .securityIdSource("ISIN").leg("MKT")
                .orderQty(new BigDecimal("100.00000000")).cashOrderQty(new BigDecimal("17000.50000000"))
                .placeQty(new BigDecimal("90.00000000")).avgPx(new BigDecimal("169.75000000"))
                .pendingOrderQty(new BigDecimal("120.00000000")).pendingPrice(new BigDecimal("171.00000000"))
                .cumQty(new BigDecimal("40.00000000")).leavesQty(new BigDecimal("60.00000000"))
                .allocQty(new BigDecimal("30.00000000")).positionEffect("OPEN")
                .securityDesc("Apple Inc").securityType("COMMON_STOCK").maturityMonthYear("202703")
                .strikePrice(new BigDecimal("175.00000000")).priceType("PER_UNIT").putOrCall(1)
                .underlyingSecurityType("COMMON_STOCK").ordType(OrdType.STOP_LIMIT)
                .price(new BigDecimal("170.25000000")).stopPx(new BigDecimal("165.50000000"))
                .securityId("US0378331005").side(Side.BUY).symbol("AAPL").timeInForce(TimeInForce.DAY)
                .transactTime(OffsetDateTime.parse("2026-12-27T09:30:00.123Z"))
                .exDestination("XNAS").settlCurrency("USD")
                .expireTime(OffsetDateTime.parse("2026-12-28T21:00:00Z")).securityExchange("XNGS")
                .text("the client's text").rejectReason("Too late to cancel")
                .notices(List.of(new org.example.common.model.query.OrderNotice()
                        .type("CANCEL_REJECT").severity(org.example.common.model.query.NoticeSeverity.WARNING)
                        .text("Too late").time(OffsetDateTime.parse("2026-12-27T09:31:00.123456Z"))))
                .orderReceivedTime(OffsetDateTime.parse("2026-12-27T09:29:59Z"))
                .ackTime(OffsetDateTime.parse("2026-12-27T09:29:59.500Z"))
                .marketSendTime(OffsetDateTime.parse("2026-12-27T09:30:00.200Z"))
                .marketAckTime(OffsetDateTime.parse("2026-12-27T09:30:00.400Z"))
                .state(State.LIVE).cancelState(CancelState.PCXL)
                .build();
    }

    /** A fill of the search with a value in every field, made with the contract's own model. */
    private static ExecutionDto fullExecution() {
        return ExecutionDto.builder()
                .id(51L).execId("ORD-2-F2").orderId("ORD-2").rootOrderId("ORD-0")
                .symbol("AAPL").securityId("US0378331005").securityIdSource(SecurityIdSource.ISIN).execType("F")
                .lastQty(new BigDecimal("15.00000000")).lastPx(new BigDecimal("169.50000000"))
                .lastMkt("XNAS").lastCapacity("A")
                .cumQty(new BigDecimal("40.00000000")).leavesQty(new BigDecimal("60.00000000"))
                .avgPx(new BigDecimal("169.75000000"))
                .transactTime(OffsetDateTime.parse("2026-12-27T09:30:05.250Z"))
                .status(ExecutionStatus.APPLIED).execRefId("ORD-2-F1").orderVersion(6L)
                .build();
    }

    /** The order of the one SNAPSHOT event that this row of the search gives; SNAPSHOT_END must follow it. */
    private static JsonNode snapshotOf(String row) {
        List<JsonNode> events = orderEvents("""
                {"content":[%s],"page":{"size":500,"number":0,"totalElements":1,"totalPages":1}}""".formatted(row));
        assertEquals(List.of("SNAPSHOT", OrderEvent.SNAPSHOT_END),
                events.stream().map(event -> event.path("eventType").asString()).toList());
        return events.get(0).path("order");
    }

    private static List<JsonNode> orderEvents(String response) {
        return providerOver(response).getOrderEventStream(StreamFilter.withSnapshot(), EVERYONE)
                .takeUntil(event -> OrderEvent.SNAPSHOT_END.equals(event.getEventType()))
                .<JsonNode>map(JSON::valueToTree)
                .collectList().block(Duration.ofSeconds(10));
    }

    private static final Subscriber EVERYONE = new Subscriber(AccountEntitlement.ALL, "token");

    /** The provider, with the real client over a Query API that answers every search with {@code response}. */
    @SuppressWarnings("unchecked")
    private static KafkaEventStreamProvider providerOver(String response) {
        ObjectProvider<WebClient.Builder> web = mock(ObjectProvider.class);
        when(web.getIfAvailable(any())).thenReturn(WebClient.builder().exchangeFunction(request ->
                Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body(response)
                        .build())));
        OmsQueryClient client = new OmsQueryClient(web, "http://oms-core", 16);
        ReflectionTestUtils.setField(client, "readTimeoutMs", 5000);

        KafkaReceiver<String, byte[]> silent = mock(KafkaReceiver.class);
        when(silent.receive()).thenReturn(Flux.never());
        LivePositions reading = mock(LivePositions.class);
        when(reading.isReading()).thenReturn(true);
        return new KafkaEventStreamProvider(silent, silent, null,
                new RecordErrorPolicy(new ErrorPolicyProperties("oms-streaming-service", Duration.ofSeconds(1),
                        Duration.ofMillis(50), Duration.ofMillis(200), 2.0), mock(StreamingDeadLetterPublisher.class)),
                client, new OrderMessageMapper(), new ExecutionMessageMapper(), new FilterService(),
                new SimpleMeterRegistry(), new LateVersionFilter(100), reading);
    }
}
