package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.msg.OrderMessage;
import org.example.oms.model.OutboxMessage;
import org.example.oms.repository.OutboxRepository;
import org.example.oms.security.OmsRole;
import org.example.oms.service.MessagePublisher;
import org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor;
import org.example.oms.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0099 AC-1, AC-2, AC-3: an operator redrives a parked outbox message over the command API
 * (ops token, real filter chain). The accept of an order is made unsendable (a serialization
 * failure, dead-lettered at once) so that it parks and holds the order's later fill; the relay then
 * publishes them in order after the redrive, or parks the accept again while the cause persists.
 */
class OutboxRedriveIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final String ORDERS = "orders";
    private static final String DLT = ORDERS + ".oms-core.DLT";
    private static final String OPS = TestJwtIssuer.shared().bearer("ops-1", OmsRole.OPS);
    private static final String REDRIVE = "/api/command/admin/outbox/messages/{id}/redrive";

    @MockitoSpyBean MessagePublisher messagePublisher;
    @Autowired OutboxRepository outboxRepository;
    @Autowired OrderLifecycleCommandProcessor orderLifecycleCommandProcessor;
    @Autowired ConsumerFactory<Object, Object> consumerFactory;

    private final List<String> orders = new ArrayList<>();
    private MockMvc operator;

    @BeforeEach
    void securedOperator() {
        noAmbientCaller();
        operator = MockMvcBuilders.webAppContextSetup(webApplicationContext).apply(springSecurity()).build();
    }

    @AfterEach
    void releaseParkedAggregates() {
        outboxRepository.deleteAllByIdInBatch(outboxRepository.findAll().stream()
                .filter(row -> orders.contains(row.getAggregateId()))
                .map(OutboxMessage::getId)
                .toList());
    }

    /** AC-1 */
    @Test
    void redriveReleasesParkedRowAndHeldRowsInOrder() throws Exception {
        AtomicBoolean failing = new AtomicBoolean(true);
        String orderId = parkedAcceptWithHeldFill(failing);
        OutboxMessage parked = parkedRow(orderId);
        failing.set(false);

        MockHttpServletResponse answer = redrive(parked.getId());

        assertThat(answer.getStatus()).as(answer.getContentAsString()).isEqualTo(202);
        assertThat((Integer) JsonPath.read(answer.getContentAsString(), "$.outboxId")).isEqualTo(parked.getId().intValue());
        assertThat((Integer) JsonPath.read(answer.getContentAsString(), "$.heldBehind")).isGreaterThanOrEqualTo(1);
        assertThat((String) JsonPath.read(answer.getContentAsString(), "$.key")).isEqualTo(orderId);

        List<Long> published = ordersMessagesUntil(orderId, 3L, Duration.ofSeconds(10)).stream()
                .map(OrderMessage::getEventId).filter(id -> id >= 2L).toList();
        assertThat(published).as("the accept, then the held fill, once each").containsExactly(2L, 3L);
        awaitUntil(() -> rowsOf(orderId).isEmpty(), "no outbox row of the order left");

        MockHttpServletResponse listed = operator.perform(get("/api/query/admin/outbox/messages").header("Authorization", OPS))
                .andReturn().getResponse();
        assertThat(listed.getStatus()).isEqualTo(200);
        assertThat(listed.getContentAsString()).as("no row of the aggregate listed").doesNotContain(orderId);
    }

    /** AC-2 */
    @Test
    void redriveOfPendingOrUnknownChangesNothing() throws Exception {
        String orderId = parkedAcceptWithHeldFill(new AtomicBoolean(true));
        OutboxMessage parked = parkedRow(orderId);
        OutboxMessage held = heldRows(orderId).getFirst();

        MockHttpServletResponse conflict = redrive(held.getId());
        assertThat(conflict.getStatus()).isEqualTo(409);
        assertThat((String) JsonPath.read(conflict.getContentAsString(), "$.type")).isEqualTo("urn:oms:error:not-parked");

        MockHttpServletResponse unknown = redrive(Long.MAX_VALUE);
        assertThat(unknown.getStatus()).isEqualTo(404);
        assertThat((String) JsonPath.read(unknown.getContentAsString(), "$.type")).isEqualTo("urn:oms:error:not-found");

        assertUnchanged(held, outboxRepository.findById(held.getId()).orElseThrow());
        assertUnchanged(parked, outboxRepository.findById(parked.getId()).orElseThrow());
    }

    /** AC-3 */
    @Test
    void persistentCauseParksAgainAndKeepsHold() throws Exception {
        String orderId = parkedAcceptWithHeldFill(new AtomicBoolean(true));
        OutboxMessage parked = parkedRow(orderId);
        assertThat(deadLetters(orderId, 1, Duration.ofSeconds(10))).hasSize(1);

        assertThat(redrive(parked.getId()).getStatus()).isEqualTo(202);

        awaitUntil(() -> outboxRepository.findById(parked.getId())
                .map(row -> row.isParked() && row.getParkedAt().isAfter(parked.getParkedAt())).orElse(false),
                "parked again, later than before");
        OutboxMessage again = outboxRepository.findById(parked.getId()).orElseThrow();
        assertThat(again.getDeadLetterTopic()).isEqualTo(DLT);
        assertThat(again.getAttempts()).as("one fresh attempt").isEqualTo(1);
        assertThat(deadLetters(orderId, 2, Duration.ofSeconds(10))).as("a second dead letter").hasSize(2);
        assertThat(heldRows(orderId)).as("still held").isNotEmpty().allMatch(row -> row.getAttempts() == 0);
        assertThat(ordersMessages(orderId, TestWindows.QUIET)).noneMatch(m -> m.getEventId() >= 2L);
    }

    // --- helpers -------------------------------------------------------------------------------

    /** A new order whose accept parks (while {@code failing}) and whose fill is held behind it. */
    private String parkedAcceptWithHeldFill(AtomicBoolean failing) throws Exception {
        String orderId = createUnackOrder();
        orders.add(orderId);
        awaitUntil(() -> rowsOf(orderId).isEmpty(), "the new order published");
        doAnswer(invocation -> failing.get()
                ? CompletableFuture.failedFuture(new SerializationException("Error serializing Avro message: unknown field"))
                : invocation.callRealMethod())
                .when(messagePublisher).publishAsync(
                        argThat(row -> row != null && orderId.equals(row.getAggregateId())
                                && row.getAggregateVersion() == 2 && ORDERS.equals(row.getTopic())),
                        any());
        var accepted = orderLifecycleCommandProcessor.process(new OrderAcceptCmd().orderId(orderId).type("OrderAcceptCmd"), Instant.now());
        assertThat(accepted.isSuccess()).as(accepted.getErrorMessage()).isTrue();
        awaitUntil(() -> rowsOf(orderId).stream().anyMatch(OutboxMessage::isParked), "the accept parked");
        assertThat(postFill(orderId + "-E1", orderId, "10", null)).isEqualTo(201);
        awaitUntil(() -> !heldRows(orderId).isEmpty(), "the fill held behind the parked accept");
        return orderId;
    }

    private MockHttpServletResponse redrive(long id) throws Exception {
        return operator.perform(post(REDRIVE, id).header("Authorization", OPS)).andReturn().getResponse();
    }

    private OutboxMessage parkedRow(String orderId) {
        return rowsOf(orderId).stream().filter(OutboxMessage::isParked).findFirst().orElseThrow();
    }

    private List<OutboxMessage> heldRows(String orderId) {
        return rowsOf(orderId).stream().filter(row -> !row.isParked() && ORDERS.equals(row.getTopic())).toList();
    }

    private List<OutboxMessage> rowsOf(String orderId) {
        return outboxRepository.findAll().stream().filter(row -> orderId.equals(row.getAggregateId())).toList();
    }

    private static void assertUnchanged(OutboxMessage before, OutboxMessage after) {
        assertThat(after.getAttempts()).isEqualTo(before.getAttempts());
        assertThat(after.getParkedAt()).isEqualTo(before.getParkedAt());
        assertThat(after.getFirstFailedAt()).isEqualTo(before.getFirstFailedAt());
        assertThat(after.getNextAttemptAt()).isEqualTo(before.getNextAttemptAt());
        assertThat(after.getDeadLetterTopic()).isEqualTo(before.getDeadLetterTopic());
    }

    private String createUnackOrder() {
        var order = new org.example.common.model.cmd.Order()
                .clOrdId("CL-" + UUID.randomUUID())
                .sessionId("SES-REDRIVE")
                .account("ACC-1")
                .symbol("AAPL")
                .side(org.example.common.model.cmd.Side.BUY)
                .ordType(org.example.common.model.cmd.OrdType.LIMIT)
                .price(new BigDecimal("170"))
                .orderQty(new BigDecimal("100"))
                .timeInForce(org.example.common.model.cmd.TimeInForce.DAY);
        var result = orderCreateCommandProcessor.process(new OrderCreateCmd().type("OrderCreateCmd").order(order), Instant.now());
        assertThat(result.isSuccess()).as(result.getErrorMessage()).isTrue();
        return result.getOrderId();
    }

    /** The key's records on the orders DLT, read until {@code expected} have arrived or {@code wait} passed. */
    private List<ConsumerRecord<String, byte[]>> deadLetters(String key, int expected, Duration wait) {
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-dlt-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(DLT));
            long deadline = System.nanoTime() + wait.toNanos();
            while (System.nanoTime() < deadline && found.size() < expected) {
                for (var record : consumer.poll(Duration.ofMillis(250))) {
                    if (key.equals(record.key())) {
                        found.add(record);
                    }
                }
            }
            for (var record : consumer.poll(Duration.ofMillis(500))) {
                if (key.equals(record.key())) {
                    found.add(record);
                }
            }
        }
        return found;
    }

    /** The order's messages on the orders topic, read to its end and then for {@code window}: nothing more is expected. */
    private List<OrderMessage> ordersMessages(String orderId, Duration window) {
        List<OrderMessage> found = new ArrayList<>();
        try (Consumer<Object, Object> consumer = ordersConsumer()) {
            TestWindows.QuietWatch watch = new TestWindows.QuietWatch(consumer, window);
            do {
                collect(consumer.poll(Duration.ofMillis(200)), orderId, found);
            } while (watch.keepReading());
        }
        return found;
    }

    /** The order's messages, read until the one with {@code eventId} arrived and {@link TestWindows#SETTLE} more, or until {@code deadline}. */
    private List<OrderMessage> ordersMessagesUntil(String orderId, long eventId, Duration deadline) {
        List<OrderMessage> found = new ArrayList<>();
        try (Consumer<Object, Object> consumer = ordersConsumer()) {
            long until = System.nanoTime() + deadline.toNanos();
            while (System.nanoTime() < until && found.stream().noneMatch(m -> m.getEventId() == eventId)) {
                collect(consumer.poll(Duration.ofMillis(200)), orderId, found);
            }
            long settled = System.nanoTime() + TestWindows.SETTLE.toNanos();
            while (System.nanoTime() < settled) {
                collect(consumer.poll(Duration.ofMillis(100)), orderId, found);
            }
        }
        return found;
    }

    private Consumer<Object, Object> ordersConsumer() {
        Properties fromStart = TestCommands.avroValues();
        fromStart.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        Consumer<Object, Object> consumer = consumerFactory.createConsumer("it-" + UUID.randomUUID(), null, null, fromStart);
        consumer.subscribe(List.of(ORDERS));
        return consumer;
    }

    private static void collect(Iterable<ConsumerRecord<Object, Object>> records, String orderId, List<OrderMessage> found) {
        for (ConsumerRecord<Object, Object> record : records) {
            if (record.value() instanceof OrderMessage message && orderId.equals(message.getOrderId())) {
                found.add(message);
            }
        }
    }
}
