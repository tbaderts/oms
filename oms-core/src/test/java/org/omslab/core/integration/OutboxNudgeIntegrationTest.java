package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.apache.kafka.clients.consumer.Consumer;
import org.omslab.common.model.Order;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.core.model.Event;
import org.omslab.core.service.OrderEventAppender;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.leadership.Role;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * SPEC-0048 AC-4: a commit is published as soon as it commits, not at the relay's next poll, and a
 * backlog larger than one batch drains in one go.
 *
 * <p>The relay polls once when the context starts and then only every {@link TestWindows#NUDGE_POLL_MS}
 * (10 minutes), so a record that arrives before the next poll could run was published by the nudge
 * (SPEC-0113 D8, D13). The class runs in a database, command topic and consumer group of its own, so
 * this context is the relay leader of its world whatever other test contexts are cached.
 */
@TestPropertySource(properties = {
        "kafka.outbox.poll-interval-ms=" + TestWindows.NUDGE_POLL_MS,
        "kafka.outbox.batch-size=5"})
class OutboxNudgeIntegrationTest extends AbstractFillFlowIntegrationTest {

    /** This class's own database, command topic and consumer group. */
    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("nudge", "commands-nudge");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-nudge");
    }

    @Autowired Leadership leadership;
    @Autowired OrderEventAppender orderEventAppender;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired ConsumerFactory<Object, Object> consumerFactory;
    @Autowired ApplicationContext applicationContext;

    @org.springframework.beans.factory.annotation.Value("${spring.datasource.url}") String datasourceUrl;
    @org.springframework.beans.factory.annotation.Value("${kafka.command-topic}") String configuredCommandTopic;

    /** The class must run in its own database and command topic, or it would lead the shared ones. */
    @Test
    void runsInItsOwnDatabaseAndTopic() {
        org.junit.jupiter.api.Assertions.assertTrue(datasourceUrl.contains("/oms_nudge"), datasourceUrl);
        assertEquals("commands-nudge", configuredCommandTopic);
    }

    @Test
    void commitIsPublishedWithoutWaitingForThePoll() throws Exception {
        assertTrue(leadership.holds(Role.OUTBOX_RELAY), "this context leads the relay of its own database");
        String orderId = createLiveOrder();

        try (Consumer<Object, Object> orders = TestConsumers.atEnd(consumerFactory, "orders")) {
            assertEquals(201, postFill(orderId + "-N", orderId, "10", null));
            long version = orderRepository.findByOrderId(orderId).orElseThrow().getVersion();

            List<Long> seen = versions(orders, orderId, Set.of(version));

            assertTrue(seen.contains(version), "the fill's order record arrived: " + seen);
            assertBeforeTheNextPoll();
        }
    }

    @Test
    void backlogLargerThanABatchDrainsInOneGo() throws Exception {
        assertTrue(leadership.holds(Role.OUTBOX_RELAY));
        String orderId = createLiveOrder();

        try (Consumer<Object, Object> orders = TestConsumers.atEnd(consumerFactory, "orders")) {
            long before = orderRepository.findByOrderId(orderId).orElseThrow().getVersion();
            // Twelve rows in one commit, so one nudge; the batch size is 5.
            transactionTemplate.executeWithoutResult(status -> {
                Order order = orderRepository.findByOrderId(orderId).orElseThrow();
                for (int i = 0; i < 12; i++) {
                    orderEventAppender.appendOrderEvent(order, Event.ACK, null);
                }
            });

            List<Long> expected = new ArrayList<>();
            for (long v = before + 1; v <= before + 12; v++) {
                expected.add(v);
            }
            List<Long> seen = versions(orders, orderId, Set.copyOf(expected));
            assertEquals(expected, seen.stream().filter(v -> v > before).toList(),
                    "all twelve, in order, before the next poll: three batches drained by one nudge");
            assertBeforeTheNextPoll();
        }
    }

    /**
     * The relay polled when the context started and polls next {@link TestWindows#NUDGE_POLL_MS} later:
     * records that arrived before then were not published by a poll.
     */
    private void assertBeforeTheNextPoll() {
        long sinceStart = System.currentTimeMillis() - applicationContext.getStartupDate();
        assertTrue(sinceStart < TestWindows.NUDGE_POLL_MS,
                "the records arrived " + sinceStart + " ms after the context started, before its next poll at "
                        + TestWindows.NUDGE_POLL_MS + " ms: the nudge published them");
    }

    /** The versions of the order's records on orders, in arrival order, once the awaited ones arrived (R1). */
    private static List<Long> versions(Consumer<Object, Object> consumer, String orderId, Set<Long> awaited)
            throws InterruptedException {
        List<Long> ids = new ArrayList<>();
        TestConsumers.collect(consumer, record -> {
            if (orderId.equals(record.key()) && record.value() instanceof OrderMessage message) {
                ids.add(message.getVersion());
            }
        }, () -> ids.containsAll(awaited), "the records " + awaited + " of " + orderId + " on orders");
        return ids;
    }
}
