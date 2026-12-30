package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.ExecutionCreateCmd;
import org.omslab.core.config.KafkaTopicProvisioner;
import org.omslab.core.model.CommandLogEntry;
import org.omslab.core.model.CommandOutcome;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.CommandLogRepository;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.kafka.errors.DeadLetterMetrics;
import org.omslab.kafka.errors.DeadLetters;
import org.omslab.core.service.command.CommandDispatcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0077 AC-1, AC-2, AC-3 and AC-5 for oms-core's command consumer: retryable failures are retried
 * within the window, failures that cannot succeed are dead-lettered at once to
 * {@code <topic>.oms-core.DLT}, and concurrency conflicts are never dead-lettered.
 *
 * <p>Runs in the spied world (SPEC-0113; retry window 3 s), so its spied dispatcher is the only consumer of its
 * command topic.
 */
class CommandErrorPolicyIntegrationTest extends AbstractSpiedWorldIntegrationTest {

    private static final String TOPIC = COMMAND_TOPIC;
    private static final String DLT = TOPIC + ".oms-core.DLT";

    @Autowired MeterRegistry meterRegistry;
    @Autowired KafkaListenerEndpointRegistry listeners;
    @Autowired KafkaTopicProvisioner provisioner;
    @Autowired OrderEventRepository orderEvents;
    @Autowired CommandLogRepository commandLog;
    @Autowired org.omslab.core.service.command.HeldKeys heldKeys;
    @Value("${kafka.error-policy.retry-for}") Duration retryFor;
    @Value("${spring.kafka.consumer.group-id}") String groupId;

    @BeforeEach
    void everyConsumerOwnsOnePartition() throws Exception {
        // A rebalance while consumers are still joining would hand a record to another consumer, which
        // restarts its back-off; wait until each consumer owns exactly one partition.
        MessageListenerContainer container = listeners.getListenerContainers().stream()
                .filter(c -> List.of(c.getContainerProperties().getTopics()).contains(TOPIC))
                .findFirst()
                .orElseThrow();
        ContainerTestUtils.waitForAssignment(container, provisioner.commandPartitions());
        var consumers = ((ConcurrentMessageListenerContainer<?, ?>) container).getContainers();
        // Six consumers joining one group on a fresh topic can take longer than the usual timeout.
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!(consumers.size() == provisioner.commandPartitions()
                && consumers.stream().allMatch(c -> c.getAssignedPartitions() != null && c.getAssignedPartitions().size() == 1))) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("The listener's consumers did not settle on one partition each");
            }
            Thread.sleep(100);
        }
    }

    @Test
    void retryableFailureRetriedThenProcessedOnce() throws Exception {
        String orderId = createLiveOrder();
        AtomicInteger calls = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<TopicPartition> where = new java.util.concurrent.atomic.AtomicReference<>();
        List<Long> committedWhileFailing = new java.util.concurrent.CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            if (calls.incrementAndGet() <= 2) {
                if (where.get() != null) {
                    committedWhileFailing.add(committed(where.get()));
                }
                throw new IllegalStateException("database unavailable");
            }
            return invocation.callRealMethod();
        }).when(commandDispatcher).dispatch(argThat(fillOf(orderId, orderId + "-E1")), any());

        var sent = send(orderId, fill(orderId + "-E1", orderId, "10"));
        where.set(new TopicPartition(sent.topic(), sent.partition()));

        awaitUntil(() -> executionCount(orderId) == 1, "the fill applied after two retryable failures");
        assertThat(calls.get()).isEqualTo(3);
        assertThat(committedWhileFailing).as("the offset is not committed past the record while it fails")
                .allMatch(offset -> offset <= sent.offset());
        awaitUntil(() -> committed(where.get()) > sent.offset(), "the offset committed after success");
        Thread.sleep(TestWindows.QUIET.toMillis());
        assertThat(executionCount(orderId)).as("applied once").isEqualTo(1);
        assertThat(deadLetters(orderId, 0, TestWindows.QUIET)).as("nothing dead-lettered").isEmpty();
    }

    @Test
    void retryableFailurePastWindowDeadLettered() throws Exception {
        String orderId = createLiveOrder();
        String other = createLiveOrder();
        doThrow(new IllegalStateException("database unavailable"))
                .when(commandDispatcher).dispatch(argThat(fillOf(orderId, orderId + "-E1")), any());
        double before = deadLettered("IllegalStateException");

        var sent = send(orderId, fill(orderId + "-E1", orderId, "10"));
        // Another order's: this order's commands are held from now on (SPEC-0149).
        sendTo(sent.partition(), other, fill(other + "-E1", other, "20"));

        // read on for one more retry window: a re-dead-letter of E1 would come only after it
        List<ConsumerRecord<String, byte[]>> dead = deadLetters(orderId, 1, TIMEOUT.plus(retryFor), retryFor);
        assertThat(dead).hasSize(1);
        ConsumerRecord<String, byte[]> record = dead.getFirst();
        assertThat(record.value()[0]).as("the original Avro bytes, magic byte first").isZero();
        assertThat(header(record, KafkaHeaders.DLT_ORIGINAL_TOPIC)).isEqualTo(TOPIC);
        assertThat(record.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_PARTITION)).isNotNull();
        assertThat(record.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_OFFSET)).isNotNull();
        assertThat(header(record, KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains("database unavailable");
        assertThat(header(record, DeadLetters.HEADER_SOURCE)).isEqualTo("consumer");
        assertThat(header(record, DeadLetters.HEADER_SERVICE)).isEqualTo("oms-core");

        awaitUntil(() -> executionCount(other) == 1, "the next fill on the partition applied");
        assertThat(deadLettered("IllegalStateException") - before).isEqualTo(1.0);
    }

    @Test
    void nonRetryableFailureDeadLetteredAtOnce() throws Exception {
        String orderId = createLiveOrder();
        // Orders of their own: a dead letter holds its order's later commands (SPEC-0149).
        String deniedOrder = createLiveOrder();
        String other = createLiveOrder();
        AtomicInteger npe = new AtomicInteger();
        AtomicInteger denied = new AtomicInteger();
        doAnswer(invocation -> {
            npe.incrementAndGet();
            throw new NullPointerException("execution.lastPx");
        }).when(commandDispatcher).dispatch(argThat(fillOf(orderId, orderId + "-NPE")), any());
        doAnswer(invocation -> {
            denied.incrementAndGet();
            throw new PermissionDeniedDataAccessException("insert into executions",
                    new SQLException("permission denied for table executions", "42501"));
        }).when(commandDispatcher).dispatch(argThat(fillOf(deniedOrder, deniedOrder + "-DENIED")), any());
        long sent = System.nanoTime();

        var first = send(orderId, fill(orderId + "-NPE", orderId, "10"));
        sendTo(first.partition(), deniedOrder, fill(deniedOrder + "-DENIED", deniedOrder, "10"));
        sendTo(first.partition(), other, fill(other + "-OK", other, "10"));

        awaitUntil(() -> executionCount(other) == 1, "the fill behind the two dead letters applied");
        Duration took = Duration.ofNanos(System.nanoTime() - sent);
        assertThat(deadLetters(orderId, 1, TIMEOUT)).hasSize(1);
        assertThat(deadLetters(deniedOrder, 1, TIMEOUT)).hasSize(1);
        assertThat(npe.get()).as("a null pointer is not retried").isEqualTo(1);
        assertThat(denied.get()).as("a permission error is not retried").isEqualTo(1);
        assertThat(took).as("no back-off spent on them").isLessThan(retryFor);
    }

    @Test
    void concurrencyConflictNeverDeadLettered() throws Exception {
        String orderId = createLiveOrder();
        long until = System.nanoTime() + retryFor.plusSeconds(1).toNanos();
        doAnswer(invocation -> {
            if (System.nanoTime() < until) {
                throw new ConcurrencyFailureException("order " + orderId + " changed meanwhile");
            }
            return invocation.callRealMethod();
        }).when(commandDispatcher).dispatch(argThat(fillOf(orderId, orderId + "-E1")), any());

        send(orderId, fill(orderId + "-E1", orderId, "10"));

        awaitUntil(() -> executionCount(orderId) == 1, "the fill applied once the conflict cleared, past the window");
        assertThat(heldKeys.heldBehind(orderId, org.omslab.core.service.command.CommandOrigin.rest("it", java.time.Instant.now())))
                .as("a conflict holds nothing (SPEC-0149 AC-10)").isEmpty();
        assertThat(deadLetters(orderId, 0, TestWindows.QUIET)).isEmpty();
    }

    /**
     * SPEC-0134 AC-4: a transient failure inside a pipeline task leaves the listener, so the fill is
     * delivered again and applied once: one execution row, the fill's event at the next version, one
     * message per topic, and a FAILED command log row before the APPLIED one.
     */
    @Test
    void faultInsideATaskIsRetriedAndAppliedOnce() throws Exception {
        String orderId = createLiveOrder();
        String execId = orderId + "-E1";
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                throw new QueryTimeoutException("canceling statement due to statement timeout");
            }
            return invocation.callRealMethod();
        }).when(stageOrderExecution).execute(argThat(applies(execId)));

        send(orderId, fill(execId, orderId, "10"));

        awaitUntil(() -> executionCount(orderId) == 1, "the fill applied on redelivery");
        awaitUntil(() -> published("oms_order_executions", orderId) == 1, "the fill with its order published");
        awaitUntil(() -> published("oms_executions", orderId) == 1, "the execution published");
        awaitUntil(() -> published("orders", orderId) == 3, "the filled order published");
        Thread.sleep(TestWindows.QUIET.toMillis());

        assertThat(calls.get()).as("failed once, then ran").isEqualTo(2);
        assertThat(executionCount(orderId)).as("applied once").isEqualTo(1);
        List<OrderEvent> events = orderEvents.findByOrderIdOrderByVersionAsc(orderId);
        assertThat(events).extracting(OrderEvent::getVersion).as("create, accept, fill").containsExactly(1L, 2L, 3L);
        assertThat(events.getLast().getExecId()).isEqualTo(execId);
        assertThat(fillOutcomes(orderId)).containsExactly(CommandOutcome.FAILED, CommandOutcome.APPLIED);
        assertThat(published("oms_order_executions", orderId)).as("one fill with its order").isEqualTo(1);
        assertThat(published("oms_executions", orderId)).as("one execution").isEqualTo(1);
        assertThat(published("orders", orderId)).as("one order message per event").isEqualTo(3);
        assertThat(deadLetters(orderId, 0, TestWindows.QUIET)).as("nothing dead-lettered").isEmpty();
    }

    /**
     * SPEC-0134 AC-5: a programming error inside a pipeline task is dead-lettered without a retry and
     * recorded as FAILED, not REFUSED; nothing of the fill is kept, and the partition moves on.
     */
    @Test
    void programmingErrorInsideATaskIsDeadLetteredAtOnce() throws Exception {
        String orderId = createLiveOrder();
        String broken = orderId + "-NPE";
        String other = createLiveOrder();
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            calls.incrementAndGet();
            throw new NullPointerException("order.avgPx");
        }).when(stageOrderExecution).execute(argThat(applies(broken)));
        double before = deadLettered("NullPointerException");
        long sent = System.nanoTime();

        var failing = send(orderId, fill(broken, orderId, "10"));
        // Another order's: this order's commands are held from now on (SPEC-0149).
        sendTo(failing.partition(), other, fill(other + "-OK", other, "20"));

        awaitUntil(() -> executionCount(other) == 1, "the fill behind the dead letter applied");
        Duration took = Duration.ofNanos(System.nanoTime() - sent);
        List<ConsumerRecord<String, byte[]>> dead = deadLetters(orderId, 1, TIMEOUT);
        assertThat(dead).hasSize(1);
        assertThat(dead.getFirst().value()[0]).as("the original Avro bytes, magic byte first").isZero();
        assertThat(header(dead.getFirst(), KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains("order.avgPx");
        assertThat(calls.get()).as("a null pointer inside a task is not retried").isEqualTo(1);
        assertThat(took).as("no back-off spent on it").isLessThan(retryFor);

        assertThat(executionRepository.findByOrderIdAndExecId(orderId, broken)).as("the failed fill is not kept").isEmpty();
        List<OrderEvent> events = orderEvents.findByOrderIdOrderByVersionAsc(orderId);
        assertThat(events).extracting(OrderEvent::getVersion).as("create and accept, no fill").containsExactly(1L, 2L);
        assertThat(fillOutcomes(orderId)).as("the fault is FAILED, never REFUSED").containsExactly(CommandOutcome.FAILED);
        awaitUntil(() -> published("oms_executions", other) == 1, "the other order's fill published");
        Thread.sleep(TestWindows.QUIET.toMillis());
        assertThat(published("oms_executions", orderId)).as("the failed fill is not published").isZero();
        assertThat(deadLettered("NullPointerException") - before).isEqualTo(1.0);
    }

    /** SPEC-0077 AC-9: the command listener's container runs with the policy's error handler. */
    @Test
    void listenerFactoryUsesThePolicy(@Autowired org.springframework.kafka.listener.DefaultErrorHandler commandErrorHandler) {
        MessageListenerContainer container = listeners.getListenerContainers().stream()
                .filter(c -> List.of(c.getContainerProperties().getTopics()).contains(TOPIC))
                .findFirst()
                .orElseThrow();
        for (var child : ((ConcurrentMessageListenerContainer<?, ?>) container).getContainers()) {
            assertThat(child.getCommonErrorHandler()).isSameAs(commandErrorHandler);
        }
    }

    private static org.mockito.ArgumentMatcher<Command> fillOf(String orderId, String execId) {
        return c -> c instanceof ExecutionCreateCmd fill && fill.getExecution() != null
                && orderId.equals(fill.getExecution().getOrderId()) && execId.equals(fill.getExecution().getExecId());
    }

    /** The pipeline's context for the fill {@code execId}. */
    private static org.mockito.ArgumentMatcher<OrderTaskContext> applies(String execId) {
        return context -> context != null && context.getExecution() != null && execId.equals(context.getExecution().getExecId());
    }

    /** The outcomes of the order's fill commands in the command log, one per attempt, oldest first. */
    private List<CommandOutcome> fillOutcomes(String orderId) {
        return commandLog.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                .filter(entry -> "ExecutionCreateCmd".equals(entry.getType()))
                .map(CommandLogEntry::getOutcome)
                .toList();
    }

    /** The records under {@code key} on {@code topic} so far. */
    private static int published(String topic, String key) {
        try {
            return TestConsumers.count(topic, record -> key.equals(record.key()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private double deadLettered(String exception) {
        var counter = meterRegistry.find(DeadLetterMetrics.DEAD_LETTERS)
                .tags("service", "oms-core", "topic", TOPIC, "side", "consumer", "exception", exception).counter();
        return counter == null ? 0 : counter.count();
    }

    private static String header(ConsumerRecord<?, ?> record, String key) {
        return new String(record.headers().lastHeader(key).value(), StandardCharsets.UTF_8);
    }

    /** The records on the dead-letter topic under this key, read for {@code wait} once the first arrives. */
    /** The listener group's committed offset on {@code partition} (the next to read), -1 when none. */
    private long committed(TopicPartition partition) {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            var offset = admin.listConsumerGroupOffsets(groupId).partitionsToOffsetAndMetadata()
                    .get(10, java.util.concurrent.TimeUnit.SECONDS).get(partition);
            return offset == null ? -1 : offset.offset();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The key's records on the DLT. Reads until {@code expected} have arrived, then {@link
     * TestWindows#SETTLE} more to catch a duplicate, or until {@code wait} has passed; with {@code
     * expected} 0 it reads up to the topic's end and then watches for {@code wait} (SPEC-0091 R1, R2).
     */
    private static List<ConsumerRecord<String, byte[]>> deadLetters(String key, int expected, Duration wait) {
        return deadLetters(key, expected, wait, TestWindows.SETTLE);
    }

    /** As above, reading {@code settle} on after the expected records, to catch a later duplicate. */
    private static List<ConsumerRecord<String, byte[]>> deadLetters(String key, int expected, Duration wait,
            Duration settle) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-dlt-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(DLT));
            if (expected == 0) {
                TestWindows.QuietWatch watch = new TestWindows.QuietWatch(consumer, wait);
                do {
                    for (var record : consumer.poll(Duration.ofMillis(250))) {
                        if (key.equals(record.key())) {
                            found.add(record);
                        }
                    }
                } while (watch.keepReading());
                return found;
            }
            long deadline = System.nanoTime() + wait.toNanos();
            while (System.nanoTime() < deadline && found.size() < expected) {
                for (var record : consumer.poll(Duration.ofMillis(250))) {
                    if (key.equals(record.key())) {
                        found.add(record);
                    }
                }
            }
            if (found.size() >= expected) {
                long settled = System.nanoTime() + settle.toNanos();
                while (System.nanoTime() < settled) {
                    for (var record : consumer.poll(Duration.ofMillis(100))) {
                        if (key.equals(record.key())) {
                            found.add(record);
                        }
                    }
                }
            }
        }
        return found;
    }
}
