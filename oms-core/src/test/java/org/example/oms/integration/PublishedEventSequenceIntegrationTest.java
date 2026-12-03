package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.LongStream;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCancelRequestCmd;
import org.example.common.model.msg.Execution;
import org.example.common.model.msg.OrderExecution;
import org.example.common.model.msg.OrderMessage;
import org.example.oms.mapper.OrderMapper;
import org.example.oms.model.OrderEvent;
import org.example.oms.service.execution.ExecutionCommandProcessor;
import org.example.oms.service.execution.ExecutionCommandProcessor.ExecutionProcessingResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * SPEC-0088: an order's transaction sequence ({@code txNr} = {@code order_events.version}) as
 * consumers see it. Per order, the published {@code eventId}s start at 1 and rise by exactly 1 per
 * change, in topic order, with no gaps and no repeats; the execution records of a change carry the
 * same number as {@code orderVersion}; refusals and races consume no number.
 *
 * <p>Reads the real topics from the earliest offset. Records from other tests stay on them, so every
 * assertion filters by this test's order ids. The orders are standalone (their own root), so one
 * order's records share one partition and offset order is publish order.
 */
class PublishedEventSequenceIntegrationTest extends AbstractOrderTreeIntegrationTest {

    private static final String ORDERS = "orders";
    private static final String EXECUTIONS = "oms_executions";
    private static final String ORDER_EXECUTIONS = "oms_order_executions";
    /** How long to keep reading after the expected records arrived, so that a repeat would show. */
    private static final Duration SETTLE = Duration.ofSeconds(2);

    @Autowired TransactionTemplate transactionTemplate;
    @Autowired ExecutionCommandProcessor executionCommandProcessor;
    @Autowired OrderMapper orderMapper;

    // AC-1
    @Test
    void lifecyclePublishesEventIdsOneToFourInOrder() throws Exception {
        String orderId = filledOrder();

        List<Long> published = eventIds(orderId, 4);

        assertEquals(List.of(1L, 2L, 3L, 4L), published, "eventIds in topic order");
        assertEquals(events(orderId).stream().map(OrderEvent::getVersion).toList(), published,
                "each eventId is the order_events.version of its change");
        assertEquals(4, order(orderId).getTxNr(), "the last eventId is the order's txNr");
    }

    // AC-2
    @Test
    void executionRecordsCarryTheOrderMessagesEventId() throws Exception {
        String orderId = filledOrder();

        List<ConsumerRecord<Object, Object>> records = consume(List.of(ORDERS, EXECUTIONS, ORDER_EXECUTIONS),
                rs -> orderMessages(rs, orderId).size() >= 4
                        && values(rs, Execution.class, orderId).size() >= 2
                        && values(rs, OrderExecution.class, orderId).size() >= 2);

        for (String fill : List.of("F1", "F2")) {
            String execId = orderId + "-" + fill;
            Execution execution = values(records, Execution.class, orderId).stream()
                    .filter(e -> execId.equals(e.getExecId())).findFirst().orElseThrow();
            OrderExecution orderExecution = values(records, OrderExecution.class, orderId).stream()
                    .filter(e -> execId.equals(e.getExecId())).findFirst().orElseThrow();
            long eventId = orderMessages(records, orderId).stream()
                    .filter(m -> m.getCumQty().compareTo(execution.getCumQty()) == 0)
                    .mapToLong(OrderMessage::getEventId).findFirst().orElseThrow();

            assertEquals(eventId, execution.getOrderVersion(), EXECUTIONS + " orderVersion of " + execId);
            assertEquals(eventId, orderExecution.getOrderVersion(), ORDER_EXECUTIONS + " orderVersion of " + execId);
        }
        assertEquals(List.of(3L, 4L), values(records, Execution.class, orderId).stream()
                .map(Execution::getOrderVersion).toList(), "the fills are the order's changes 3 and 4");
    }

    // AC-3
    @Test
    void refusedCommandsConsumeNoVersion() throws Exception {
        String orderId = ack(createDefaultOrder("1000"));
        long n = order(orderId).getTxNr();
        int eventCount = events(orderId).size();

        refusedWith(dispatch(new OrderCancelRequestCmd().type("OrderCancelRequestCmd")
                .orderId(orderId).expectedVersion(n - 1)), "Expected version " + (n - 1));
        refusedWith(dispatch(new OrderAcceptCmd().type("OrderAcceptCmd").orderId(orderId)), "LIVE");

        assertEquals(n, order(orderId).getTxNr(), "txNr unchanged");
        assertEquals(eventCount, events(orderId).size(), "no event appended");

        // The relay deletes published outbox rows, so the proof that the refusals staged nothing is
        // the topic: the next change follows the last applied one with nothing in between.
        fillMarket(orderId + "-F1", orderId, "100", "170");
        assertEquals(n + 1, order(orderId).getTxNr());
        assertEquals(sequence(n + 1), eventIds(orderId, (int) n + 1),
                "the refusals published nothing and the next change is n + 1");
    }

    // AC-4: fill A holds the order's row lock in its open transaction; fill B waits for it, then
    // applies on top (the pattern of OrderVersionIntegrationTest, SPEC-0048).
    @Test
    void concurrentFillsPublishEachVersionOnce() throws Exception {
        String orderId = createLiveOrder();
        long n = order(orderId).getTxNr();
        CountDownLatch appended = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        CompletableFuture<Void> fillA = CompletableFuture.runAsync(() -> transactionTemplate.executeWithoutResult(status -> {
            assertTrue(fillThroughPipeline(orderId, orderId + "-A", "10").isSuccess());
            appended.countDown();
            await(release);
        }));
        await(appended);
        CompletableFuture<Boolean> fillB = CompletableFuture.supplyAsync(() ->
                transactionTemplate.execute(status -> fillThroughPipeline(orderId, orderId + "-B", "20")).isSuccess());

        Thread.sleep(500);
        assertFalse(fillB.isDone(), "fill B waits on fill A");
        release.countDown();
        fillA.get(15, TimeUnit.SECONDS);
        assertTrue(fillB.get(15, TimeUnit.SECONDS), "fill B applies once A has committed");

        assertEquals(n + 2, order(orderId).getTxNr());
        assertEquals(sequence(n + 2), events(orderId).stream().map(OrderEvent::getVersion).toList(), "events n+1 and n+2");
        assertEquals(sequence(n + 2), eventIds(orderId, (int) n + 2), "each version published exactly once");
    }

    // AC-5
    @Test
    void bustPublishesTheNextVersion() throws Exception {
        String orderId = filledOrder();
        long n = order(orderId).getTxNr();

        var response = postCommand(bustJson("ExecutionBustCmd", orderId, orderId + "-F1", null));
        assertEquals(200, response.getStatus(), response.getContentAsString());

        assertEquals(n + 1, order(orderId).getTxNr());
        List<ConsumerRecord<Object, Object>> records = consume(List.of(ORDERS, EXECUTIONS),
                rs -> orderMessages(rs, orderId).size() >= n + 1
                        && values(rs, Execution.class, orderId).stream().anyMatch(e -> "H".equals(e.getExecType())));
        List<OrderMessage> messages = orderMessages(records, orderId);
        assertEquals(sequence(n + 1), messages.stream().map(OrderMessage::getEventId).toList(),
                "one order message per change, the bust's last");
        OrderMessage bustMessage = messages.getLast();
        assertEquals(0, new BigDecimal("700").compareTo(bustMessage.getCumQty()),
                "the n + 1 order message is the bust's: cumQty back to 700");
        Execution bust = values(records, Execution.class, orderId).stream()
                .filter(e -> "H".equals(e.getExecType())).findFirst().orElseThrow();
        assertEquals(n + 1, bust.getOrderVersion(), "the bust's execution record is n + 1");
    }

    // AC-6
    @Test
    void getOrderReportsTxNrEqualToEventVersion() throws Exception {
        String orderId = ack(createDefaultOrder("1000"));
        fillMarket(orderId + "-F1", orderId, "300", "170");

        mockMvc().perform(get("/api/query/orders/{orderId}", orderId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.txNr").value(3))
                .andExpect(jsonPath("$.eventVersion").value(3));
    }

    // ----------------------------------------------------------------------------------------

    /** Created (1), accepted (2), filled 300 of 1000 (3), filled the remaining 700 (4). */
    private String filledOrder() throws Exception {
        String orderId = ack(createDefaultOrder("1000"));
        fillMarket(orderId + "-F1", orderId, "300", "170");
        fillMarket(orderId + "-F2", orderId, "700", "170");
        return orderId;
    }

    private static List<Long> sequence(long last) {
        return LongStream.rangeClosed(1, last).boxed().toList();
    }

    /** The order's eventIds on the orders topic in offset order, read until {@code expected} arrived. */
    private List<Long> eventIds(String orderId, int expected) {
        return orderMessages(consume(List.of(ORDERS), rs -> orderMessages(rs, orderId).size() >= expected), orderId)
                .stream().map(OrderMessage::getEventId).toList();
    }

    /**
     * Reads the topics from the earliest offset until {@code done} holds, then for {@link #SETTLE}
     * longer, so that a duplicate published after the expected records would be seen.
     */
    private List<ConsumerRecord<Object, Object>> consume(
            List<String> topics, Predicate<List<ConsumerRecord<Object, Object>>> done) {
        Properties fromStart = TestCommands.avroValues();
        fromStart.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<ConsumerRecord<Object, Object>> records = new ArrayList<>();
        try (Consumer<Object, Object> consumer =
                consumerFactory.createConsumer("it-" + UUID.randomUUID(), null, null, fromStart)) {
            consumer.subscribe(topics);
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (!done.test(records) && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(200)).forEach(records::add);
            }
            long settle = System.nanoTime() + SETTLE.toNanos();
            while (System.nanoTime() < settle) {
                consumer.poll(Duration.ofMillis(200)).forEach(records::add);
            }
        }
        return records;
    }

    private static List<OrderMessage> orderMessages(List<ConsumerRecord<Object, Object>> records, String orderId) {
        return values(records, OrderMessage.class, orderId);
    }

    /** The values of type {@code type} about {@code orderId}, in the order they were read. */
    private static <T> List<T> values(List<ConsumerRecord<Object, Object>> records, Class<T> type, String orderId) {
        return records.stream()
                .map(ConsumerRecord::value)
                .filter(type::isInstance)
                .map(type::cast)
                .filter(v -> orderId.equals(orderIdOf(v)))
                .toList();
    }

    private static String orderIdOf(Object value) {
        return switch (value) {
            case OrderMessage m -> m.getOrderId();
            case Execution e -> e.getOrderId();
            case OrderExecution oe -> oe.getOrderId();
            default -> null;
        };
    }

    /** A fill through the real pipeline, as the REST controller and the Kafka listener call it. */
    private ExecutionProcessingResult fillThroughPipeline(String orderId, String execId, String qty) {
        ExecutionCreateCmd command = new ExecutionCreateCmd()
                .type("ExecutionCreateCmd")
                .execution(new org.example.common.model.cmd.Execution().symbol("AAPL")
                        .execId(execId)
                        .orderId(orderId)
                        .lastQty(new BigDecimal(qty))
                        .lastPx(new BigDecimal("170"))
                        .execType("F")
                        .lastMkt("XSIM"));
        return executionCommandProcessor.process(orderMapper.toExecution(command.getExecution()), command);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(15, TimeUnit.SECONDS), "latch");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
