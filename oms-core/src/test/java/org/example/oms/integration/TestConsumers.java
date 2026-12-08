package org.example.oms.integration;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.core.ConsumerFactory;

/**
 * Reading topics in integration tests (SPEC-0113). The outbound topics are shared by every test world
 * and hold the records of every class that ran before, so a reader that waits for new records starts
 * at the end ({@link #atEnd}), never at the beginning. Every deadline is {@link TestWindows#PATIENT}.
 */
final class TestConsumers {

    private TestConsumers() {}

    /**
     * A consumer of {@code topic} with Avro values in a group of its own, whose position on every
     * partition is fixed at the topic's end before it is returned: it sees exactly the records produced
     * after this call, and never reads the backlog.
     */
    static Consumer<Object, Object> atEnd(ConsumerFactory<Object, Object> factory, String topic) throws InterruptedException {
        Properties properties = TestCommands.avroValues();
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
        Consumer<Object, Object> consumer = factory.createConsumer("it-" + UUID.randomUUID(), null, null, properties);
        consumer.subscribe(List.of(topic));
        Await.until("a reader of " + topic + " assigned its partitions", TestWindows.PATIENT, () -> {
            consumer.poll(TestWindows.POLL_STEP);
            return !consumer.assignment().isEmpty();
        });
        for (TopicPartition partition : consumer.assignment()) {
            consumer.position(partition);
        }
        return consumer;
    }

    /** The first value the consumer reads that matches, within {@link TestWindows#PATIENT}. */
    static Object first(Consumer<Object, Object> consumer, Predicate<Object> wanted, String what) throws InterruptedException {
        Object[] found = new Object[1];
        Await.until(what, TestWindows.PATIENT, () -> {
            for (ConsumerRecord<Object, Object> record : consumer.poll(TestWindows.POLL_STEP)) {
                if (wanted.test(record.value())) {
                    found[0] = record.value();
                    return true;
                }
            }
            return false;
        });
        return found[0];
    }

    /**
     * Hands every record read to {@code sink} until {@code done} holds (within {@link TestWindows#PATIENT}),
     * then reads {@link TestWindows#SETTLE} more, so that a duplicate still shows (R1).
     */
    static void collect(Consumer<Object, Object> consumer, java.util.function.Consumer<ConsumerRecord<Object, Object>> sink,
            BooleanSupplier done, String what) throws InterruptedException {
        Await.until(what, TestWindows.PATIENT, () -> {
            consumer.poll(TestWindows.POLL_STEP).forEach(sink);
            return done.getAsBoolean();
        });
        Await.holdsFor("reading on for a duplicate after: " + what, TestWindows.SETTLE, () -> {
            consumer.poll(TestWindows.POLL_STEP).forEach(sink);
            return true;
        });
    }

    /** Every value the consumer reads during the window. */
    static List<Object> readFor(Consumer<Object, Object> consumer, Duration window) throws InterruptedException {
        List<Object> values = new ArrayList<>();
        Await.holdsFor("reading for " + window, window, () -> {
            consumer.poll(TestWindows.POLL_STEP).forEach(r -> values.add(r.value()));
            return true;
        });
        return values;
    }

    /**
     * The records on {@code topic} from its beginning to its current end that match, read as raw bytes
     * with assigned partitions (no group). 0 when the topic does not exist: nothing was ever written to it.
     */
    static int count(String topic, Predicate<ConsumerRecord<String, byte[]>> which) throws InterruptedException {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, AbstractKafkaPostgresIntegrationTest.kafka.getBootstrapServers(),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, org.apache.kafka.common.serialization.StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, org.apache.kafka.common.serialization.ByteArrayDeserializer.class,
                ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(config)) {
            List<PartitionInfo> partitions = consumer.listTopics(TestWindows.PATIENT).containsKey(topic)
                    ? consumer.partitionsFor(topic, TestWindows.PATIENT)
                    : List.of();
            if (partitions.isEmpty()) {
                return 0;
            }
            List<TopicPartition> assigned = partitions.stream().map(p -> new TopicPartition(topic, p.partition())).toList();
            consumer.assign(assigned);
            consumer.seekToBeginning(assigned);
            Map<TopicPartition, Long> end = consumer.endOffsets(assigned, TestWindows.PATIENT);
            int[] count = {0};
            Await.until("reading " + topic + " to its end", TestWindows.PATIENT, () -> {
                for (ConsumerRecord<String, byte[]> record : consumer.poll(TestWindows.POLL_STEP)) {
                    if (which.test(record)) {
                        count[0]++;
                    }
                }
                return assigned.stream().allMatch(p -> consumer.position(p) >= end.get(p));
            });
            return count[0];
        }
    }
}
