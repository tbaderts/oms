package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.Order;
import org.omslab.common.model.msg.CommandHeader;
import org.omslab.common.model.msg.ExecutionCreateCmd;
import org.omslab.common.model.msg.OrderAcceptCmd;
import org.omslab.common.model.msg.OrderCancelRejectCmd;
import org.omslab.common.model.msg.OrderCancelRequestCmd;
import org.omslab.common.model.msg.OrderReplaceRequestCmd;
import org.omslab.core.model.CommandLogEntry;
import org.omslab.core.model.CommandOutcome;
import org.omslab.core.repository.CommandLogRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.support.KafkaHeaders;

/**
 * SPEC-0205: an id that comes again over Kafka with other content is no repeat. A fact of the venue is
 * dead-lettered and holds its order tree; a request is refused and acknowledged. The same content is
 * a repeat, and acknowledged, whatever its header or the scale of its numbers. Over REST:
 * {@link DuplicateCommandIntegrationTest}.
 */
class ConflictingRepeatIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired CommandLogRepository commandLogRepository;
    @Autowired JdbcTemplate jdbc;

    /** AC-1, AC-8. */
    @Test
    void sameExecIdWithOtherQuantityOrPriceIsDeadLettered() throws Exception {
        for (String[] other : new String[][] {{"60", "170", "lastQty 50 -> 60"}, {"50", "171", "lastPx 170 -> 171"}}) {
            String orderId = createLiveOrder();
            String execId = orderId + "-E1";
            applied(orderId, fill(id(), execId, orderId, "50", "170"));
            Snapshot before = snapshot(orderId);
            String commandId = id();

            send(orderId, fill(commandId, execId, orderId, other[0], other[1]));

            assertKeptAndHeld(orderId, commandId, "execId " + execId, "with other content: " + other[2]);
            assertUnchanged(before);
        }
    }

    /** AC-2, AC-8: a new trade under a used commandId is not lost. */
    @Test
    void newExecIdUnderAUsedCommandIdIsDeadLettered() throws Exception {
        String orderId = createLiveOrder();
        String commandId = id();
        applied(orderId, fill(commandId, orderId + "-E1", orderId, "50", "170"));
        Snapshot before = snapshot(orderId);

        send(orderId, fill(commandId, orderId + "-E2", orderId, "50", "170"));

        assertKeptAndHeld(orderId, commandId, "commandId " + commandId,
                "with other content: execId " + orderId + "-E1 -> " + orderId + "-E2");
        assertUnchanged(before);
    }

    /**
     * AC-2, AC-8: a fill of a market order stores its commandId on the client order too, so a sibling's
     * fill under the same id meets it only there.
     */
    @Test
    void fillWhoseCommandIdIsOnTheClientOrderIsDeadLettered() throws Exception {
        String client = createClientOrder("1000");
        String first = ack(placed(client, "100"));
        String second = ack(placed(client, "100"));
        String commandId = id();
        applied(first, fill(commandId, first + "-E1", first, "50", "170"));
        Snapshot clientBefore = snapshot(client);
        Snapshot before = snapshot(second);

        send(second, fill(commandId, second + "-E1", second, "50", "170"));

        assertKeptAndHeld(second, commandId, "commandId " + commandId, "another command on order " + client);
        assertUnchanged(before);
        assertUnchanged(clientBefore);
    }

    /** AC-3, AC-8: over REST the numbers keep the scale they were sent with; over Kafka they have the schema's. */
    @Test
    void sameFillAtAnotherScaleIsAcknowledged() throws Exception {
        String orderId = createLiveOrder();
        String execId = orderId + "-E1";
        String commandId = id();
        assertThat(postCommand("{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"" + commandId + "\",\"execution\":{"
                + "\"symbol\":\"AAPL\",\"execId\":\"" + execId + "\",\"orderId\":\"" + orderId + "\","
                + "\"lastQty\":100,\"lastPx\":170}}").getStatus()).isEqualTo(201);

        assertRepeatsOfTheFillAreAcknowledged(orderId, execId, commandId, "100");
    }

    /** AC-3: a fill that is stored is a repeat, even under the commandId of another fill. */
    @Test
    void storedFillUnderTheCommandIdOfAnotherFillIsAcknowledged() throws Exception {
        String orderId = createLiveOrder();
        String commandId = id();
        applied(orderId, fill(commandId, orderId + "-E1", orderId, "50", "170"));
        applied(orderId, fill(id(), orderId + "-E2", orderId, "30", "171"));
        Snapshot before = snapshot(orderId);

        send(orderId, fill(commandId, orderId + "-E2", orderId, "30", "171"));
        awaitUntil(() -> logOf(orderId, commandId).size() == 2, "the repeat handled");

        assertRefused(orderId, commandId, "already applied", orderId + "-E2");
        assertNotKept(orderId);
        assertUnchanged(before);
    }

    /** AC-4. */
    @Test
    void originalFillAfterABustOrCorrectionIsAcknowledged() throws Exception {
        for (boolean bust : new boolean[] {true, false}) {
            String orderId = createLiveOrder();
            String execId = orderId + "-E1";
            String commandId = id();
            applied(orderId, fill(commandId, execId, orderId, "50", "170"));
            assertThat(postCommand(bust
                            ? bustJson("ExecutionBustCmd", orderId, execId, null)
                            : correctJson(orderId, execId, orderId + "-E1C", "40", "169"))
                    .getStatus()).isEqualTo(200);

            assertRepeatsOfTheFillAreAcknowledged(orderId, execId, commandId, "50");
        }
    }

    /** AC-5, AC-8: another venue fact under the id of the accept. */
    @Test
    void venueFactUnderAUsedCommandIdIsDeadLettered() throws Exception {
        String orderId = createOrder(null, "ACC-PRJ", "CL-" + UUID.randomUUID());
        String commandId = id();
        send(orderId, new OrderAcceptCmd(TestCommands.header(commandId), orderId));
        awaitUntil(() -> logOf(orderId, commandId).size() == 1, "the accept handled");
        Snapshot before = snapshot(orderId);

        send(orderId, new OrderCancelRejectCmd(TestCommands.header(commandId), orderId, "Too late"));

        assertKeptAndHeld(orderId, commandId, "commandId " + commandId,
                "with other content: type OrderAcceptCmd -> OrderCancelRejectCmd");
        assertUnchanged(before);
    }

    /** AC-5, AC-8: a request's sender can make it again, so it is refused and not kept. */
    @Test
    void requestWithOtherContentIsRefusedAndAcknowledged() throws Exception {
        String orderId = createLiveOrder();
        String commandId = id();
        applied(orderId, new OrderReplaceRequestCmd(TestCommands.header(commandId), orderId, null, decimal("165")), commandId);
        Snapshot before = snapshot(orderId);

        send(orderId, new OrderReplaceRequestCmd(TestCommands.header(commandId), orderId, null, decimal("166")));
        awaitUntil(() -> logOf(orderId, commandId).size() == 2, "the second request handled");

        assertRefused(orderId, commandId, "with other content: price 165 -> 166");
        assertNotKept(orderId);
        assertUnchanged(before);
    }

    /** AC-6. */
    @Test
    void otherHeaderValuesAreARepeat() throws Exception {
        String orderId = createLiveOrder();
        String commandId = id();
        applied(orderId, new OrderCancelRequestCmd(TestCommands.header(commandId), orderId), commandId);
        Snapshot before = snapshot(orderId);

        CommandHeader other = CommandHeader.newBuilder()
                .setCommandId(commandId)
                .setSentAt(Instant.now().plusSeconds(60))
                .setCorrelationId("another-correlation")
                .setCausationId("4711")
                .setProducer("another-producer")
                .setExpectedOrderVersion(99L)
                .build();
        send(orderId, new OrderCancelRequestCmd(other, orderId));
        awaitUntil(() -> logOf(orderId, commandId).size() == 2, "the repeat handled");

        assertRefused(orderId, commandId, "Duplicate command");
        assertNotKept(orderId);
        assertUnchanged(before);
    }

    // --- helpers -------------------------------------------------------------------------------

    private record Snapshot(String orderId, long version, BigDecimal cumQty, long executions, int events) {}

    private Snapshot snapshot(String orderId) throws Exception {
        awaitUntil(() -> staged(orderId) == 0, "the relay has published what " + orderId + " staged");
        return current(orderId);
    }

    private Snapshot current(String orderId) {
        Order order = order(orderId);
        BigDecimal cumQty = order.getCumQty() == null ? BigDecimal.ZERO : order.getCumQty().stripTrailingZeros();
        return new Snapshot(orderId, order.getVersion(), cumQty, executionCount(orderId), events(orderId).size());
    }

    private void assertUnchanged(Snapshot before) {
        assertThat(current(before.orderId())).isEqualTo(before);
        assertThat(staged(before.orderId())).as("nothing staged").isZero();
    }

    private int staged(String orderId) {
        return jdbc.queryForObject("select count(*) from outbox where order_id = ?", Integer.class, orderId);
    }

    /** The same fill with the same commandId, then with a new one: both acknowledged, neither kept. */
    private void assertRepeatsOfTheFillAreAcknowledged(String orderId, String execId, String commandId, String lastQty)
            throws Exception {
        Snapshot before = snapshot(orderId);
        String newId = id();

        send(orderId, fill(commandId, execId, orderId, lastQty, "170"));
        send(orderId, fill(newId, execId, orderId, lastQty, "170"));
        awaitUntil(() -> logOf(orderId, commandId).size() == 2 && logOf(orderId, newId).size() == 1, "both repeats handled");

        assertRefused(orderId, commandId, "Duplicate command");
        assertRefused(orderId, newId, "Execution already applied");
        assertNotKept(orderId);
        assertUnchanged(before);
    }

    private void assertKeptAndHeld(String orderId, String commandId, String... reasonParts) throws Exception {
        awaitUntil(() -> heldRows(orderId) == 1, orderId + " is held");
        List<ConsumerRecord<String, byte[]>> dead = deadLetters(orderId, TIMEOUT, 1);
        assertThat(dead).as("one dead letter").hasSize(1);
        assertThat(header(dead.getFirst(), KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN))
                .isEqualTo("org.omslab.core.config.VenueFactRefusedException");
        assertThat(header(dead.getFirst(), KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains(reasonParts);
        assertRefused(orderId, commandId, reasonParts);
        assertThat(logOf(orderId, commandId).stream().filter(e -> e.getOutcome() != CommandOutcome.APPLIED))
                .as("one attempt").hasSize(1);
    }

    private void assertRefused(String orderId, String commandId, String... reasonParts) {
        CommandLogEntry last = logOf(orderId, commandId).getLast();
        assertThat(last.getOutcome()).isEqualTo(CommandOutcome.REFUSED);
        assertThat(last.getReason()).contains(reasonParts);
    }

    private void assertNotKept(String orderId) {
        assertThat(deadLetters(orderId, TestWindows.QUIET, 0)).as("not dead-lettered").isEmpty();
        assertThat(heldRows(orderId)).as("holds nothing").isZero();
    }

    private int heldRows(String key) {
        return jdbc.queryForObject("select count(*) from held_command_keys where record_key = ?", Integer.class, key);
    }

    private void applied(String orderId, ExecutionCreateCmd fill) throws Exception {
        applied(orderId, fill, fill.getHeader().getCommandId());
    }

    private void applied(String orderId, Object command, String commandId) throws Exception {
        send(orderId, command);
        awaitUntil(() -> logOf(orderId, commandId).size() == 1, commandId + " handled");
        assertThat(logOf(orderId, commandId).getFirst().getOutcome()).isEqualTo(CommandOutcome.APPLIED);
    }

    private List<CommandLogEntry> logOf(String orderId, String commandId) {
        return commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                .filter(entry -> commandId.equals(entry.getCommandId()))
                .toList();
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private static BigDecimal decimal(String value) {
        return new BigDecimal(value).setScale(4, RoundingMode.UNNECESSARY);
    }

    private static ExecutionCreateCmd fill(String commandId, String execId, String orderId, String lastQty, String lastPx) {
        ExecutionCreateCmd fill = fill(execId, orderId, lastQty);
        fill.setHeader(TestCommands.header(commandId));
        fill.getExecution().setLastPx(decimal(lastPx));
        return fill;
    }

    private static String header(ConsumerRecord<?, ?> record, String key) {
        return new String(record.headers().lastHeader(key).value(), StandardCharsets.UTF_8);
    }

    /** The key's records on the dead-letter topic: until {@code expected} came and a little longer, or all within a quiet watch. */
    private List<ConsumerRecord<String, byte[]>> deadLetters(String key, Duration wait, int expected) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-conflict-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(commandTopic + ".oms-core.DLT"));
            long deadline = System.nanoTime() + wait.toNanos();
            while (found.size() < expected && System.nanoTime() < deadline) {
                collect(consumer, key, found);
            }
            TestWindows.QuietWatch watch = new TestWindows.QuietWatch(consumer, expected == 0 ? wait : TestWindows.SETTLE);
            do {
                collect(consumer, key, found);
            } while (watch.keepReading());
        }
        return found;
    }

    private static void collect(KafkaConsumer<String, byte[]> consumer, String key, List<ConsumerRecord<String, byte[]>> found) {
        for (ConsumerRecord<String, byte[]> record : consumer.poll(Duration.ofMillis(200))) {
            if (key.equals(record.key())) {
                found.add(record);
            }
        }
    }
}
