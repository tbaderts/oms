package org.example.streaming.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.example.common.model.msg.Execution;
import org.example.common.model.msg.OrderMessage;
import org.example.common.model.msg.State;
import org.example.common.model.query.OrderDto;
import org.example.streaming.client.OmsQueryClient;
import org.example.streaming.model.ExecutionDto;
import org.example.streaming.model.ExecutionEvent;
import org.example.streaming.model.FilterCondition;
import org.example.streaming.model.OrderEvent;
import org.example.streaming.model.StreamFilter;
import org.example.streaming.security.AccountEntitlement;
import org.example.streaming.security.TestTokens;
import org.example.streaming.service.EventStreamProvider;
import org.example.streaming.service.KafkaEventStreamProvider;
import org.example.streaming.service.Subscriber;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.messaging.rsocket.RSocketRequester;
import org.springframework.messaging.rsocket.RSocketStrategies;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.rsocket.metadata.BearerTokenAuthenticationEncoder;
import org.springframework.security.rsocket.metadata.BearerTokenMetadata;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.MimeTypeUtils;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.utility.DockerImageName;

import io.confluent.kafka.serializers.KafkaAvroSerializer;
import io.rsocket.exceptions.CustomRSocketException;
import io.rsocket.metadata.WellKnownMimeType;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * SPEC-0105 AC-7, end to end in the streaming service: over the real RSocket server, with real Kafka
 * records, subscriber R1 (entitled to A1) receives O1 and its fill in the snapshot and the new A1
 * order and fill live, and nothing of A2. Subscriber RA (every account) receives the A2 order and
 * fill, which proves they were consumed before R1's stream is checked. oms-core is a mock that
 * answers each snapshot by the token it is given; it must be given the subscriber's own token.
 */
@SpringBootTest(properties = {
    // streaming.kafka.enabled is left unset: the application.yml default (true) applies (SPEC-0119 AC-3).
    "streaming.kafka.topics.orders=" + EntitledStreamIntegrationTest.ORDERS,
    "streaming.kafka.topics.executions=" + EntitledStreamIntegrationTest.EXECUTIONS,
    "spring.kafka.consumer.group-id=streaming-entitlement-it",
    "spring.kafka.properties.schema.registry.url=" + EntitledStreamIntegrationTest.REGISTRY,
    "spring.rsocket.server.port=0",
    "server.port=0"
})
@ExtendWith(OutputCaptureExtension.class)
class EntitledStreamIntegrationTest {

    static final String ORDERS = "orders-entitled";
    static final String EXECUTIONS = "executions-entitled";
    static final String REGISTRY = "mock://streaming-entitlement-it";

    static final ConfluentKafkaContainer kafka = new ConfluentKafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.9.3"));

    static {
        kafka.start();
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(ORDERS, 2, (short) 1), new NewTopic(EXECUTIONS, 2, (short) 1)))
                    .all().get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    @TestConfiguration
    static class LocalIssuer {
        @Bean
        @Primary
        ReactiveJwtDecoder testJwtDecoder() {
            return TestTokens.decoder();
        }
    }

    @MockitoBean OmsQueryClient omsQueryClient;
    @Autowired EventStreamProvider provider;
    @Autowired RSocketStrategies strategies;
    @Value("${local.rsocket.server.port}") int rsocketPort;

    private final String run = UUID.randomUUID().toString().substring(0, 8);
    private final String r1Token = TestTokens.token("r1", List.of("A1"));
    private final String raToken = TestTokens.token("ra", List.of("*"));

    private KafkaProducer<String, byte[]> raw;
    private KafkaAvroSerializer serializer;
    private RSocketRequester requester;
    private final List<Disposable> subscriptions = new CopyOnWriteArrayList<>();

    /** SPEC-0119 AC-3: with streaming.kafka.enabled unset (its default, true) the streams come from Kafka. */
    @Test
    void theProviderIsKafka() {
        assertThat(provider).isInstanceOf(KafkaEventStreamProvider.class);
    }

    @BeforeEach
    void setUp() throws Exception {
        raw = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class));
        serializer = new KafkaAvroSerializer();
        serializer.configure(Map.of("schema.registry.url", REGISTRY, "auto.register.schemas", true), false);
        requester = RSocketRequester.builder()
                .rsocketStrategies(strategies.mutate().encoder(new BearerTokenAuthenticationEncoder()).build())
                .websocket(URI.create("ws://localhost:" + rsocketPort + "/trade-blotter/stream"));
        awaitReceiversReading();
    }

    @AfterEach
    void tearDown() {
        subscriptions.forEach(Disposable::dispose);
        requester.dispose();
        raw.close();
        serializer.close();
    }

    @Test
    void subscriberReceivesOnlyEntitledSnapshotAndLiveEvents() throws Exception {
        String o1 = "O1-" + run;
        String o2 = "O2-" + run;
        // oms-core filters the snapshot by the token it is sent: R1's holds O1 only, RA's both.
        when(omsQueryClient.fetchOrderSnapshot(any(), anyInt(), eq(r1Token)))
                .thenReturn(orderSnapshot(order(o1, "A1")));
        when(omsQueryClient.fetchOrderSnapshot(any(), anyInt(), eq(raToken)))
                .thenReturn(orderSnapshot(order(o1, "A1"), order(o2, "A2")));
        when(omsQueryClient.fetchExecutionSnapshot(any(), anyInt(), eq(r1Token)))
                .thenReturn(executionSnapshot(stored(o1)));
        when(omsQueryClient.fetchExecutionSnapshot(any(), anyInt(), eq(raToken)))
                .thenReturn(executionSnapshot(stored(o1), stored(o2)));

        List<OrderEvent> r1Orders = subscribe("orders.stream", r1Token, OrderEvent.class);
        List<ExecutionEvent> r1Fills = subscribe("executions.stream", r1Token, ExecutionEvent.class);
        List<OrderEvent> raOrders = subscribe("orders.stream", raToken, OrderEvent.class);
        List<ExecutionEvent> raFills = subscribe("executions.stream", raToken, ExecutionEvent.class);
        await(() -> r1Orders.stream().anyMatch(e -> OrderEvent.SNAPSHOT_END.equals(e.getEventType()))
                && r1Fills.stream().anyMatch(e -> OrderEvent.SNAPSHOT_END.equals(e.getEventType()))
                && raOrders.stream().anyMatch(e -> OrderEvent.SNAPSHOT_END.equals(e.getEventType()))
                && raFills.stream().anyMatch(e -> OrderEvent.SNAPSHOT_END.equals(e.getEventType())), "every snapshot sent");

        String n1 = "N1-" + run;
        String n2 = "N2-" + run;
        sendOrder(n1, "A1");
        sendFill(n1, "A1");
        sendOrder(n2, "A2");
        sendFill(n2, "A2");

        // RA received the A2 order and fill, so the service has consumed them.
        await(() -> raOrders.stream().anyMatch(e -> n2.equals(e.getOrderId()))
                && raFills.stream().anyMatch(e -> n2.equals(e.getOrderId()))
                && raOrders.stream().anyMatch(e -> n1.equals(e.getOrderId()))
                && raFills.stream().anyMatch(e -> n1.equals(e.getOrderId())), "RA received every live event");
        await(() -> r1Orders.stream().anyMatch(e -> n1.equals(e.getOrderId()))
                && r1Fills.stream().anyMatch(e -> n1.equals(e.getOrderId())), "R1 received the A1 events");
        Thread.sleep(500);

        assertThat(orderIds(r1Orders)).containsExactly(o1, n1);
        assertThat(fillOrderIds(r1Fills)).containsExactly(o1, n1);
        assertThat(orderIds(raOrders)).contains(o1, o2, n1, n2);
        verify(omsQueryClient, atLeastOnce()).fetchOrderSnapshot(any(), anyInt(), eq(r1Token));
        verify(omsQueryClient, atLeastOnce()).fetchExecutionSnapshot(any(), anyInt(), eq(r1Token));
    }

    /**
     * SPEC-0169 AC-1, end to end: an order and a fill that stop matching the subscriber's filter arrive as
     * leave events that name the row and its version and nothing else of it. The A2 order that stops
     * matching as well was never sent to R1, so R1 hears nothing about it.
     */
    @Test
    void aLeaveEventReachesTheClient() throws Exception {
        String o1 = "L1-" + run;
        String o2 = "L2-" + run;
        when(omsQueryClient.fetchOrderSnapshot(any(), anyInt(), eq(r1Token))).thenReturn(orderSnapshot(order(o1, "A1")));
        when(omsQueryClient.fetchExecutionSnapshot(any(), anyInt(), eq(r1Token))).thenReturn(executionSnapshot(stored(o1)));
        List<Map<String, Object>> orders = subscribe("orders.stream", r1Token, StreamFilter.eq("state", "LIVE"), JSON);
        List<Map<String, Object>> fills = subscribe("executions.stream", r1Token, StreamFilter.eq("status", "APPLIED"), JSON);
        await(() -> orders.size() == 2 && fills.size() == 2, "both snapshots sent");

        sendOrder(o2, "A2", State.LIVE, 1L);
        sendOrder(o2, "A2", State.FILLED, 2L);
        sendOrder(o1, "A1", State.FILLED, 4L);
        sendFill(o1, o1 + "-F0", "A1", "H", 5L);
        await(() -> orders.size() > 2 && fills.size() > 2, "both leave events");
        Thread.sleep(500);

        assertThat(orders).hasSize(3);
        assertThat(present(orders.getLast())).containsOnlyKeys("eventType", "orderId", "eventId", "sequenceNumber", "timestamp")
                .containsEntry("eventType", "LEAVE").containsEntry("orderId", o1).containsEntry("eventId", 4);
        assertThat(fills).hasSize(3);
        assertThat(present(fills.getLast())).containsOnlyKeys("eventType", "orderId", "execId", "sequenceNumber", "timestamp")
                .containsEntry("eventType", "LEAVE").containsEntry("orderId", o1)
                .containsEntry("execId", o1 + "-F0").containsEntry("sequenceNumber", 5);
    }

    /**
     * SPEC-0170 AC-7, end to end: the client is told which condition was refused and why, nothing was asked
     * of oms-core, and the log has one warning with the subscriber instead of an error.
     */
    @Test
    void aRefusedFilterEndsTheStreamWithItsReason(CapturedOutput output) {
        String token = TestTokens.token("refused-" + run, List.of("A1"));
        String reason = "Filter not accepted: orderQty LIKE \"10\": operator not available for this field";

        StepVerifier.create(requester.route("orders.stream")
                        .metadata(new BearerTokenMetadata(token),
                                MimeTypeUtils.parseMimeType(WellKnownMimeType.MESSAGE_RSOCKET_AUTHENTICATION.getString()))
                        .data(StreamFilter.and(FilterCondition.like("orderQty", "10")))
                        .retrieveFlux(OrderEvent.class))
                // SPEC-0174: a code of its own, so that a client does not try the same filter again
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(CustomRSocketException.class,
                                refused -> assertThat(refused.errorCode()).isEqualTo(0x301))
                        .hasMessage(reason))
                .verify(Duration.ofSeconds(10));

        verify(omsQueryClient, never()).fetchOrderSnapshot(any(), anyInt(), eq(token));
        assertThat(output.toString().lines().filter(line -> line.contains("Filter not accepted")))
                .singleElement().asString().contains("WARN").contains("refused-" + run).contains(reason);
        assertThat(output.toString()).doesNotContain("Error in orders stream");
    }

    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {
    };

    /** The fields of an event as the client reads them, without the ones that are null. */
    private static Map<String, Object> present(Map<String, Object> event) {
        return event.entrySet().stream().filter(field -> field.getValue() != null)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private <T> List<T> subscribe(String route, String token, Class<T> type) {
        return subscribe(route, token, StreamFilter.withSnapshot(), ParameterizedTypeReference.forType(type));
    }

    private <T> List<T> subscribe(String route, String token, StreamFilter filter, ParameterizedTypeReference<T> type) {
        List<T> received = new CopyOnWriteArrayList<>();
        subscriptions.add(requester.route(route)
                .metadata(new BearerTokenMetadata(token),
                        MimeTypeUtils.parseMimeType(WellKnownMimeType.MESSAGE_RSOCKET_AUTHENTICATION.getString()))
                .data(filter)
                .retrieveFlux(type)
                .subscribe(received::add));
        return received;
    }

    /** The receivers start at the latest offset (SPEC-0092): send probes until each one reads. */
    private void awaitReceiversReading() throws Exception {
        Subscriber all = new Subscriber(AccountEntitlement.ALL, "probe");
        List<OrderEvent> orders = new CopyOnWriteArrayList<>();
        List<ExecutionEvent> fills = new CopyOnWriteArrayList<>();
        Disposable o = provider.getOrderEventStream(StreamFilter.liveOnly(), all).subscribe(orders::add);
        Disposable f = provider.getExecutionEventStream(StreamFilter.liveOnly(), all).subscribe(fills::add);
        try {
            String probe = "PROBE-" + run;
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (orders.isEmpty() || fills.isEmpty()) {
                if (System.nanoTime() > deadline) {
                    throw new AssertionError("the receivers did not start");
                }
                sendOrder(probe, "PROBE");
                sendFill(probe, "PROBE");
                Thread.sleep(500);
            }
        } finally {
            o.dispose();
            f.dispose();
        }
    }

    private void sendOrder(String orderId, String account) throws Exception {
        sendOrder(orderId, account, State.LIVE, 1L);
    }

    private void sendOrder(String orderId, String account, State state, long eventId) throws Exception {
        OrderMessage message = new OrderMessage();
        message.setOrderId(orderId);
        message.setRootOrderId(orderId);
        message.setAccount(account);
        message.setSymbol("AAPL");
        message.setState(state);
        message.setEventId(eventId);
        raw.send(new ProducerRecord<>(ORDERS, orderId, serializer.serialize(ORDERS, message))).get(10, TimeUnit.SECONDS);
    }

    private void sendFill(String orderId, String account) throws Exception {
        sendFill(orderId, orderId + "-F1", account, "F", 2L);
    }

    private void sendFill(String orderId, String execId, String account, String execType, long orderVersion) throws Exception {
        Execution fill = Execution.newBuilder().setExecId(execId).setOrderId(orderId).setSymbol("AAPL")
                .setLastQty(BigDecimal.TEN.setScale(8)).setExecType(execType).setOrderVersion(orderVersion).setAccount(account).build();
        raw.send(new ProducerRecord<>(EXECUTIONS, orderId, serializer.serialize(EXECUTIONS, fill))).get(10, TimeUnit.SECONDS);
    }

    private static OrderDto order(String orderId, String account) {
        return OrderDto.builder().id(1L).orderId(orderId).account(account).eventVersion(1L).build();
    }

    private static ExecutionDto stored(String orderId) {
        return ExecutionDto.builder().orderId(orderId).execId(orderId + "-F0").symbol("AAPL").orderVersion(1L).build();
    }

    private static OmsQueryClient.OrderSnapshot orderSnapshot(OrderDto... rows) {
        return new OmsQueryClient.OrderSnapshot(Flux.fromArray(rows), Mono.just((long) rows.length));
    }

    private static OmsQueryClient.ExecutionSnapshot executionSnapshot(ExecutionDto... rows) {
        return new OmsQueryClient.ExecutionSnapshot(Flux.fromArray(rows), Mono.just((long) rows.length));
    }

    private static List<String> orderIds(List<OrderEvent> events) {
        return events.stream().filter(e -> !OrderEvent.SNAPSHOT_END.equals(e.getEventType()))
                .map(OrderEvent::getOrderId).toList();
    }

    private static List<String> fillOrderIds(List<ExecutionEvent> events) {
        return events.stream().filter(e -> !OrderEvent.SNAPSHOT_END.equals(e.getEventType()))
                .map(ExecutionEvent::getOrderId).toList();
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            Thread.sleep(100);
        }
    }
}
