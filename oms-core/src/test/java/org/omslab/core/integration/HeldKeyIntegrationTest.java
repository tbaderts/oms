package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.omslab.common.model.State;
import org.omslab.common.model.msg.ExecutionCreateCmd;
import org.omslab.common.model.msg.OrderCancelCmd;
import org.omslab.core.model.CommandLogEntry;
import org.omslab.core.model.CommandOutcome;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.repository.CommandLogRepository;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.security.OmsRole;
import org.omslab.core.service.PipelineFaultException;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.command.CommandOrigin;
import org.omslab.core.service.command.HeldKeys;
import org.omslab.core.service.command.RecordPosition;
import org.omslab.core.service.endofday.OrderExpiryService;
import org.omslab.core.service.execution.tasks.StageOrderExecutionTask;
import org.omslab.core.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.jayway.jsonpath.JsonPath;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0149: once a command is dead-lettered, no later command of its order tree is applied until the
 * tree's dead letters have been redriven, in their order. The fault is a programming error in one of the
 * fill's tasks, for the execution ids in {@link #broken}, so it is dead-lettered without a retry.
 */
class HeldKeyIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final String TOPIC = "commands-held";
    private static final String DLT = TOPIC + ".oms-core.DLT";
    private static final String REDRIVE = "/api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive";

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("held", TOPIC);
        registry.add("spring.kafka.consumer.group-id", () -> "oms-held");
    }

    @MockitoSpyBean StageOrderExecutionTask stageOrderExecution;
    @MockitoSpyBean(name = "deadLetterTemplate") org.springframework.kafka.core.KafkaTemplate<String, byte[]> deadLetterTemplate;
    @Autowired CommandDispatcher dispatcher;
    @Autowired OrderExpiryService expiry;
    @Autowired OrderEventRepository orderEvents;
    @Autowired CommandLogRepository commandLog;
    @Autowired MeterRegistry meterRegistry;
    @Autowired JdbcTemplate jdbc;

    private final Set<String> broken = ConcurrentHashMap.newKeySet();

    @BeforeEach
    void nothingHeldAndOneFault() throws Exception {
        jdbc.update("delete from held_command_keys");
        doAnswer(invocation -> {
            throw new NullPointerException("order.avgPx");
        }).when(stageOrderExecution).execute(argThat(context -> context != null && context.getExecution() != null
                && broken.contains(context.getExecution().getExecId())));
    }

    /** AC-1 */
    @Test
    void aDeadLetteredCommandHoldsItsKey() throws Exception {
        String orderId = createLiveOrder();

        RecordMetadata where = deadLetterAFill(orderId, "E1");

        assertThat(jdbc.queryForList("select * from held_command_keys")).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("topic", TOPIC).containsEntry("record_partition", where.partition())
                .containsEntry("record_offset", where.offset()).containsEntry("record_key", orderId)
                .containsEntry("root_order_id", orderId).containsEntry("cause", "NullPointerException")
                .containsEntry("redriven_at", null));
        assertThat(heldTrees()).isEqualTo(1.0);
    }

    /** A record that cannot be decoded names no order, but its key does. */
    @Test
    void anUndecodableRecordHoldsItsKey() throws Exception {
        String orderId = createLiveOrder();

        RecordMetadata where = sendBytes(orderId, new byte[] {9, 9, 9});

        awaitUntil(() -> holds().equals(List.of(position(where))), "the undecodable record holds");
        assertThat(postCancelRequest(orderId).getStatus()).isEqualTo(409);
    }

    /** AC-2 */
    @Test
    void aLaterCommandOfTheKeyIsHeld() throws Exception {
        String orderId = createLiveOrder();
        RecordMetadata fill = deadLetterAFill(orderId, "E1");
        int events = events(orderId).size();
        double heldBefore = consumed("OrderCancelCmd", "held");
        double failedBefore = consumed("OrderCancelCmd", "failed");
        OrderCancelCmd cancel = new OrderCancelCmd(TestCommands.header(), orderId, "by the venue");

        RecordMetadata where = send(orderId, cancel);

        awaitUntil(() -> deadLetters(orderId).size() == 2, "the cancel on the dead-letter topic");
        ConsumerRecord<String, byte[]> dead = deadLetters(orderId).getLast();
        assertThat(header(dead, HeldKeys.HELD_BEHIND_HEADER)).isEqualTo(position(fill).toString());
        awaitUntil(() -> committed("oms-held", where) > where.offset(), "its offset committed");
        assertThat(events(orderId)).as("no new event").hasSize(events);
        assertThat(state(orderId)).isEqualTo(State.LIVE);
        assertThat(logOf(orderId, cancel.getHeader().getCommandId().toString())).as("one attempt").singleElement().satisfies(entry -> {
            assertThat(entry.getOutcome()).isEqualTo(CommandOutcome.REFUSED);
            assertThat(entry.getReason()).isEqualTo("Held behind " + position(fill));
        });
        assertThat(holds()).containsExactly(position(fill), position(where));
        assertThat(heldTrees()).as("one tree").isEqualTo(1.0);
        assertThat(consumed("OrderCancelCmd", "held")).isEqualTo(heldBefore + 1);
        assertThat(consumed("OrderCancelCmd", "failed")).isEqualTo(failedBefore);
    }

    /** AC-3 */
    @Test
    void anotherKeyOnThePartitionIsApplied() throws Exception {
        String orderId = createLiveOrder();
        String other = createLiveOrder();
        RecordMetadata fill = deadLetterAFill(orderId, "E1");

        sendTo(fill.partition(), other, fill(other + "-E1", other, "10"));

        awaitUntil(() -> executionCount(other) == 1, "the other order's fill applied");
        assertThat(holds()).containsExactly(position(fill));
    }

    /** AC-4 */
    @Test
    void redrivingInOrderRestoresTheSequence() throws Exception {
        String orderId = createLiveOrder();
        RecordMetadata fill = deadLetterAFill(orderId, "E1");
        RecordMetadata cancel = send(orderId, new OrderCancelCmd(TestCommands.header(), orderId, "by the venue"));
        awaitUntil(() -> holds().size() == 2, "the cancel held");
        broken.clear();

        assertThat(redrive(deadLetterOf(orderId, fill)).getStatus()).isEqualTo(200);
        awaitUntil(() -> holds().equals(List.of(position(cancel))), "the fill's hold released");
        MockHttpServletResponse second = redrive(deadLetterOf(orderId, cancel));

        assertThat(second.getStatus()).as(second.getContentAsString()).isEqualTo(200);
        awaitUntil(() -> holds().isEmpty(), "the tree released");
        assertThat(events(orderId)).extracting(OrderEvent::getEvent).as("the fill, then the cancel")
                .endsWith(Event.CXL).hasSize(4);
        assertThat(events(orderId).get(2).getExecId()).isEqualTo(orderId + "-E1");
        assertThat(orderRepository.findByOrderId(orderId).orElseThrow().getCumQty()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(state(orderId)).isEqualTo(State.CXL);
        assertThat(heldTrees()).isZero();
        assertThat(postCancelRequest(orderId).getStatus()).as("refused for its state, not as held").isEqualTo(400);
    }

    /** AC-4 (D6) */
    @Test
    void anOutOfOrderRedriveIsRefused() throws Exception {
        String orderId = createLiveOrder();
        RecordMetadata fill = deadLetterAFill(orderId, "E1");
        RecordMetadata cancel = send(orderId, new OrderCancelCmd(TestCommands.header(), orderId, "by the venue"));
        awaitUntil(() -> holds().size() == 2, "the cancel held");

        MockHttpServletResponse answer = redrive(deadLetterOf(orderId, cancel));

        assertThat(answer.getStatus()).isEqualTo(422);
        assertThat((String) JsonPath.read(answer.getContentAsString(), "$.type")).isEqualTo("urn:oms:error:not-redrivable");
        assertThat((String) JsonPath.read(answer.getContentAsString(), "$.detail")).contains(position(fill).toString());
        assertThat(holds()).containsExactly(position(fill), position(cancel));
    }

    /** AC-5 */
    @Test
    void aCommandBetweenTwoRedrivesIsHeld() throws Exception {
        String orderId = createLiveOrder();
        RecordMetadata first = deadLetterAFill(orderId, "E1");
        RecordMetadata second = send(orderId, fill(orderId + "-E2", orderId, "20"));
        awaitUntil(() -> holds().size() == 2, "the second fill held");
        broken.clear();
        assertThat(redrive(deadLetterOf(orderId, first)).getStatus()).isEqualTo(200);
        awaitUntil(() -> executionCount(orderId) == 1, "the first fill applied");
        awaitUntil(() -> holds().equals(List.of(position(second))), "its hold released");

        RecordMetadata third = send(orderId, fill(orderId + "-E3", orderId, "30"));

        awaitUntil(() -> holds().equals(List.of(position(second), position(third))), "the third fill held");
        assertThat(header(deadLetterOf(orderId, third), HeldKeys.HELD_BEHIND_HEADER)).isEqualTo(position(second).toString());
        assertThat(executionCount(orderId)).isEqualTo(1);
    }

    /** AC-4: a redrive that fails again keeps its place, so the cancel cannot go ahead of the fill. */
    @Test
    void aRedriveThatFailsAgainKeepsItsPlace() throws Exception {
        String orderId = createLiveOrder();
        RecordMetadata fill = deadLetterAFill(orderId, "E1");
        RecordMetadata cancel = send(orderId, new OrderCancelCmd(TestCommands.header(), orderId, "by the venue"));
        awaitUntil(() -> holds().size() == 2, "the cancel held");

        MockHttpServletResponse answer = redrive(deadLetterOf(orderId, fill));

        assertThat(answer.getStatus()).isEqualTo(200);
        RecordPosition again = new RecordPosition(TOPIC, JsonPath.read(answer.getContentAsString(), "$.partition"),
                ((Number) JsonPath.read(answer.getContentAsString(), "$.offset")).longValue());
        // Both holds stand for a moment: the old one goes only after the new one is stored.
        awaitUntil(() -> holds().equals(List.of(again, position(cancel))), "the new dead letter's hold in place of the old one");
        assertThat(redrive(deadLetterOf(orderId, cancel)).getStatus()).as("still not the cancel's turn").isEqualTo(422);

        broken.clear();
        assertThat(redrive(deadLetterAt(orderId, again.offset())).getStatus()).isEqualTo(200);
        awaitUntil(() -> holds().equals(List.of(position(cancel))), "the fill handled");
        assertThat(redrive(deadLetterOf(orderId, cancel)).getStatus()).isEqualTo(200);
        awaitUntil(() -> holds().isEmpty(), "the tree released");
        assertThat(state(orderId)).isEqualTo(State.CXL);
        assertThat(orderRepository.findByOrderId(orderId).orElseThrow().getCumQty()).isEqualByComparingTo(BigDecimal.TEN);
    }

    /** AC-9: the dead letter could not be written, and the record delivered again is applied: nothing is left to redrive. */
    @Test
    void aHoldWithoutADeadLetterGoesWhenItsRecordIsAppliedAfterAll() throws Exception {
        String orderId = createLiveOrder();
        broken.add(orderId + "-E1");
        java.util.concurrent.atomic.AtomicInteger heldAtTheSend = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(invocation -> {
            if (heldAtTheSend.get() > 0) {
                return invocation.callRealMethod();
            }
            heldAtTheSend.set(holds().size());
            broken.clear();
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("no leader"));
        }).when(deadLetterTemplate).send(org.mockito.ArgumentMatchers.<ProducerRecord<String, byte[]>>any());

        send(orderId, fill(orderId + "-E1", orderId, "10"));

        awaitUntil(() -> executionCount(orderId) == 1, "the fill applied when it was delivered again");
        assertThat(heldAtTheSend.get()).isEqualTo(1);
        awaitUntil(() -> holds().isEmpty(), "its hold gone");
        assertThat(deadLetters(orderId)).isEmpty();
        assertThat(postCancelRequest(orderId).getStatus()).isEqualTo(200);
    }

    /** AC-6 */
    @Test
    void aRestCommandOfAHeldOrderAnswers409() throws Exception {
        String parent = createLiveOrder();
        String child = createLiveOrder(parent, "ACC-PRJ");
        RecordMetadata fill = deadLetterAFill(child, "E1");

        for (String orderId : List.of(child, parent)) {
            int events = events(orderId).size();
            MockHttpServletResponse answer = postCancelRequest(orderId);

            assertThat(answer.getStatus()).as(answer.getContentAsString()).isEqualTo(409);
            String body = answer.getContentAsString();
            assertThat((String) JsonPath.read(body, "$.type")).isEqualTo("urn:oms:error:key-held");
            assertThat((String) JsonPath.read(body, "$.title")).isEqualTo("Order Held");
            assertThat((String) JsonPath.read(body, "$.orderId")).isEqualTo(orderId);
            assertThat((String) JsonPath.read(body, "$.heldBehind")).isEqualTo(position(fill).toString());
            assertThat(events(orderId)).as("nothing applied").hasSize(events);
        }
        assertThat(holds()).as("a REST command holds nothing").containsExactly(position(fill));
    }

    /** AC-7 */
    @Test
    void expirySkipsAHeldOrderAndExpiresItAfterRelease() throws Exception {
        String orderId = createLiveOrder();
        deadLetterAFill(orderId, "E1");
        Instant later = Instant.now().plus(Duration.ofDays(10));
        double skipped = endOfDay("skipped");
        double failed = endOfDay("failures");

        expiry.expireDue(later);

        assertThat(state(orderId)).isEqualTo(State.LIVE);
        assertThat(endOfDay("skipped")).isEqualTo(skipped + 1);
        assertThat(endOfDay("failures")).as("a held order is no failure").isEqualTo(failed);

        jdbc.update("delete from held_command_keys");
        expiry.expireDue(later);

        assertThat(state(orderId)).isEqualTo(State.EXP);
    }

    /** AC-9 */
    @Test
    void aRedeliveredDeadLetterIsNotHeldByItsOwnRow() throws Exception {
        String orderId = createLiveOrder();
        RecordMetadata fill = deadLetterAFill(orderId, "E1");
        send(orderId, new OrderCancelCmd(TestCommands.header(), orderId, "by the venue"));
        awaitUntil(() -> holds().size() == 2, "the cancel held");
        var command = new org.omslab.common.model.cmd.ExecutionCreateCmd()
                .execution(new org.omslab.common.model.cmd.Execution().symbol("AAPL").execId(orderId + "-E1").orderId(orderId)
                        .lastQty(BigDecimal.TEN).lastPx(new BigDecimal("170")).execType("F").lastMkt("XSIM"));
        command.setType("ExecutionCreateCmd");
        command.setCommandId(UUID.randomUUID().toString());
        CommandOrigin redelivered = CommandOrigin.kafka("it", Instant.now(),
                new CommandOrigin.KafkaRecord(position(fill), orderId, null));

        assertThatThrownBy(() -> dispatcher.dispatch(command, redelivered)).isInstanceOf(PipelineFaultException.class);
    }

    // --- helpers -------------------------------------------------------------------------------

    /** Sends a fill that fails in one of its tasks, and waits until it holds its order. */
    private RecordMetadata deadLetterAFill(String orderId, String exec) throws Exception {
        broken.add(orderId + "-" + exec);
        ExecutionCreateCmd fill = fill(orderId + "-" + exec, orderId, "10");
        RecordMetadata where = send(orderId, fill);
        awaitUntil(() -> holds().contains(position(where)) && deadLetters(orderId).size() == 1, "the fill dead-lettered and its key held");
        return where;
    }

    private RecordMetadata sendBytes(String key, byte[] value) throws Exception {
        Map<String, Object> config = Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        try (var producer = new org.apache.kafka.clients.producer.KafkaProducer<String, byte[]>(config)) {
            return producer.send(new ProducerRecord<>(TOPIC, key, value)).get(10, TimeUnit.SECONDS);
        }
    }

    private static RecordPosition position(RecordMetadata where) {
        return new RecordPosition(where.topic(), where.partition(), where.offset());
    }

    /** Every hold, oldest first. */
    private List<RecordPosition> holds() {
        return jdbc.query("select topic, record_partition, record_offset from held_command_keys order by held_at, record_offset",
                (row, n) -> new RecordPosition(row.getString(1), row.getInt(2), row.getLong(3)));
    }

    /** The key's dead letters so far, oldest first. */
    private static List<ConsumerRecord<String, byte[]>> deadLetters(String key) {
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        try {
            TestConsumers.count(DLT, record -> key.equals(record.key()) && found.add(record));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        found.sort(Comparator.comparingLong(ConsumerRecord::timestamp));
        return found;
    }

    /** The dead letter of the command record at this position. */
    private static ConsumerRecord<String, byte[]> deadLetterOf(String key, RecordMetadata where) throws InterruptedException {
        return deadLetterAt(key, where.offset());
    }

    private static ConsumerRecord<String, byte[]> deadLetterAt(String key, long offset) throws InterruptedException {
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        awaitUntil(() -> {
            found.clear();
            deadLetters(key).stream().filter(record -> java.nio.ByteBuffer.wrap(
                    record.headers().lastHeader("kafka_dlt-original-offset").value()).getLong() == offset).forEach(found::add);
            return !found.isEmpty();
        }, "the dead letter of offset " + offset);
        return found.getFirst();
    }

    /**
     * A new token for each request. A constant would be minted when the class is initialised, which
     * CommandLogKafkaIntegrationTest does by calling {@link #committed}, and could expire before these tests run.
     */
    private static String ops() {
        return TestJwtIssuer.shared().bearer("ops-1", OmsRole.OPS);
    }

    private MockHttpServletResponse redrive(ConsumerRecord<?, ?> dead) throws Exception {
        return MockMvcBuilders.webAppContextSetup(webApplicationContext).apply(springSecurity()).build()
                .perform(post(REDRIVE, DLT, dead.partition(), dead.offset()).header("Authorization", ops()))
                .andReturn().getResponse();
    }

    private MockHttpServletResponse postCancelRequest(String orderId) throws Exception {
        return mockMvc().perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"OrderCancelRequestCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"" + UUID.randomUUID()
                        + "\",\"orderId\":\"" + orderId + "\"}")).andReturn().getResponse();
    }

    private List<OrderEvent> events(String orderId) {
        return orderEvents.findByOrderIdOrderByVersionAsc(orderId);
    }

    private List<CommandLogEntry> logOf(String orderId, String commandId) {
        return commandLog.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                .filter(entry -> commandId.equals(entry.getCommandId())).toList();
    }

    private double heldTrees() {
        return meterRegistry.get(HeldKeys.HELD_KEYS).gauge().value();
    }

    private double consumed(String type, String outcome) {
        var counter = meterRegistry.find("oms.commands.consumed").tags("type", type, "outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private double endOfDay(String what) {
        return meterRegistry.find("oms.end-of-day." + what).tag("step", "expire").counters().stream()
                .mapToDouble(io.micrometer.core.instrument.Counter::count).sum();
    }

    private static String header(ConsumerRecord<?, ?> record, String key) {
        assertThat(record.headers().lastHeader(key)).as(key).isNotNull();
        return new String(record.headers().lastHeader(key).value(), StandardCharsets.UTF_8);
    }

    /** A listener group's committed offset on the record's partition: the next one to read. */
    static long committed(String group, RecordMetadata where) {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            var offset = admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata()
                    .get(10, TimeUnit.SECONDS).get(new TopicPartition(where.topic(), where.partition()));
            return offset == null ? -1 : offset.offset();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
