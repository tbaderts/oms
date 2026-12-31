package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.omslab.common.model.ExecutionStatus;
import org.omslab.common.model.msg.ExecutionBustCmd;
import org.omslab.common.model.msg.ExecutionCorrectCmd;
import org.omslab.common.model.msg.ExecutionWhackCmd;
import org.omslab.core.model.CommandLogEntry;
import org.omslab.core.model.CommandOutcome;
import org.omslab.core.model.Event;
import org.omslab.core.repository.CommandLogRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * SPEC-0030 AC-6 and AC-7 over Kafka: bust, whack and correction arrive on the commands topic; a refusal
 * or a duplicate is acknowledged and logged REFUSED, never dead-lettered.
 */
class ExecutionLifecycleKafkaIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired CommandLogRepository commandLogRepository;

    String filled() throws Exception {
        String o = ack(createDefaultOrder("1000"));
        fillMarket(o + "-E1", o, "300", "170");
        fillMarket(o + "-E2", o, "200", "172");
        return o;
    }

    List<CommandLogEntry> entries(String commandId) {
        return commandLogRepository.findAll().stream().filter(e -> commandId.equals(e.getCommandId())).toList();
    }

    void awaitLogged(String commandId, int count) throws InterruptedException {
        awaitUntil(() -> entries(commandId).size() >= count, commandId + " logged " + count + " time(s)");
    }

    @Test
    void bustWhackAndCorrectionApplyOverKafka() throws Exception {
        String o = filled();
        String bust = "KB-" + UUID.randomUUID();
        String whack = "KW-" + UUID.randomUUID();
        String correct = "KC-" + UUID.randomUUID();
        fillMarket(o + "-E3", o, "100", "171");

        send(o, new ExecutionBustCmd(TestCommands.header(bust), o + "-E1", o));
        send(o, new ExecutionWhackCmd(TestCommands.header(whack), o + "-E2", o));
        send(o, new ExecutionCorrectCmd(TestCommands.header(correct), o, o + "-E3", o + "-E3-C",
                new BigDecimal("50.00000000"), new BigDecimal("171.00000000"), null));
        awaitLogged(correct, 1);

        for (String id : List.of(bust, whack, correct)) {
            assertEquals(CommandOutcome.APPLIED, entries(id).getFirst().getOutcome(), id + ": " + entries(id).getFirst().getReason());
        }
        assertEquals(ExecutionStatus.BUSTED, executionRepository.findByOrderIdAndExecId(o, o + "-E1").orElseThrow().getStatus());
        assertEquals(ExecutionStatus.BUSTED, executionRepository.findByOrderIdAndExecId(o, o + "-E2").orElseThrow().getStatus());
        assertEquals(ExecutionStatus.CORRECTED, executionRepository.findByOrderIdAndExecId(o, o + "-E3").orElseThrow().getStatus());
        assertEquals(0, new BigDecimal("50").compareTo(order(o).getCumQty()));
    }

    /** AC-6: refusals are acknowledged and logged, not dead-lettered. */
    @Test
    void refusedOnKafkaIsAcknowledgedAndLogged() throws Exception {
        String o = filled();
        String unknown = "KR-" + UUID.randomUUID();
        String noOrder = "KN-" + UUID.randomUUID();
        long version = order(o).getVersion();

        send(o, new ExecutionBustCmd(TestCommands.header(unknown), "NO-SUCH-EXEC", o));
        send(o, new ExecutionBustCmd(TestCommands.header(noOrder), o + "-E1", null));
        awaitLogged(noOrder, 1);
        awaitLogged(unknown, 1);

        for (String id : List.of(unknown, noOrder)) {
            List<CommandLogEntry> logged = entries(id);
            assertEquals(1, logged.size(), "one attempt: acknowledged, not retried");
            assertEquals(CommandOutcome.REFUSED, logged.getFirst().getOutcome(), logged.getFirst().getReason());
        }
        assertTrue(entries(noOrder).getFirst().getReason().contains("orderId is required"), entries(noOrder).getFirst().getReason());
        assertEquals(version, order(o).getVersion());
        assertEquals(0, deadLetterCount(o, TestWindows.QUIET), "acknowledged, not dead-lettered");
    }

    /** AC-7: a redelivered bust is a duplicate; there is one EXEC_BUST. */
    @Test
    void redeliveredOnKafkaIsAcknowledged() throws Exception {
        String o = filled();
        String k = "KD-" + UUID.randomUUID();

        send(o, new ExecutionBustCmd(TestCommands.header(k), o + "-E1", o));
        send(o, new ExecutionBustCmd(TestCommands.header(k), o + "-E1", o));
        awaitLogged(k, 2);

        assertEquals(List.of(CommandOutcome.APPLIED, CommandOutcome.REFUSED),
                entries(k).stream().map(CommandLogEntry::getOutcome).sorted().toList());
        assertEquals(1, events(o).stream().filter(e -> e.getEvent() == Event.EXEC_BUST).count());
        assertEquals(0, deadLetterCount(o, TestWindows.QUIET));
    }

    /** How many records are on commands.oms-core.DLT under this key, after waiting up to {@code wait}. */
    private static int deadLetterCount(String key, Duration wait) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-dlt-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        int count = 0;
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of("commands.oms-core.DLT"));
            // nothing expected: read to the end, then watch for wait (SPEC-0091 R2)
            TestWindows.QuietWatch watch = new TestWindows.QuietWatch(consumer, wait);
            do {
                for (ConsumerRecord<String, byte[]> record : consumer.poll(Duration.ofMillis(250))) {
                    if (key.equals(record.key())) {
                        count++;
                    }
                }
            } while (watch.keepReading());
        }
        return count;
    }
}
