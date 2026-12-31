package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.Execution;
import org.omslab.common.model.cmd.ExecutionCreateCmd;
import org.omslab.common.model.cmd.OrdType;
import org.omslab.common.model.cmd.Order;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.model.cmd.Side;
import org.omslab.common.model.cmd.TimeInForce;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.kafka.errors.ErrorPolicyProperties;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.mapper.ExecutionMessageMapper;
import org.omslab.core.mapper.OrderMessageMapper;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.model.OutboxMessage;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.repository.OrderEventRepository.StoredSnapshot;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.repository.OutboxRepository;
import org.omslab.core.service.MessagePublisher;
import org.omslab.core.service.OutboxDeadLetterPublisher;
import org.omslab.core.service.OrderEventAppender;
import org.omslab.core.service.OutboxPayloads;
import org.omslab.core.service.OutboxRelay;
import org.omslab.core.service.command.CommandDispatch;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.command.CommandOrigin;
import org.omslab.core.service.eventlog.OrderSnapshotCodec;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.sla.OrderSlaRecorder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * SPEC-0142 AC-4 and AC-5: the relay reads a batch's snapshots in one query and its executions in
 * another, and deletes what the broker acknowledged in one statement, however many rows there are.
 *
 * <p>Kafka is off in this world, so nothing but the relay built here touches the outbox: a real
 * relay over the real repositories and transactions, with a publisher that keeps the records.
 */
class OutboxBatchIntegrationTest extends AbstractSqlCountingIntegrationTest {

    private static final String READS_EVENTS = "^select .*\\border_events\\b.*";
    private static final String READS_EXECUTIONS = "^select .*\\bexecutions\\b.*";
    private static final String DELETES_OUTBOX = "^delete from outbox\\b.*";
    private static final String UPDATES_OUTBOX = "^update outbox\\b.*";

    @Autowired CommandDispatcher dispatcher;
    @Autowired OutboxRepository outboxRepository;
    @Autowired OrderEventRepository orderEventRepository;
    @Autowired ExecutionRepository executionRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired OutboxPayloads outboxPayloads;
    @Autowired OrderMessageMapper orderMessageMapper;
    @Autowired ExecutionMessageMapper executionMessageMapper;
    @Autowired OrderSnapshotCodec snapshotCodec;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;

    /** The world is shared: other classes leave rows in the outbox. */
    @BeforeEach
    void emptyOutbox() {
        jdbc.update("delete from outbox");
    }

    @Test
    void readsSnapshotsByOrderIdAndVersionPairs() {
        String a = filledOrder(2);
        String b = filledOrder(2);

        List<StoredSnapshot> found = orderEventRepository.findSnapshots(
                new String[] {a, b, a, "NO-SUCH-ORDER"}, new Long[] {1L, 3L, 99L, 1L});

        assertThat(found).extracting(event -> event.getOrderId() + "@" + event.getVersion())
                .containsExactlyInAnyOrder(a + "@1", b + "@3");
        assertThat(found).allSatisfy(event -> assertThat(event.getOrderSnapshot()).isNotNull());
    }

    @Test
    void readsExecutionsByOrderIdAndExecIdPairs() {
        String a = filledOrder(2);
        String b = filledOrder(2);

        assertThat(executionRepository.findByOrderIdsAndExecIds(
                        new String[] {a, b, a, b}, new String[] {"E1", "E2", "E9", "NO-SUCH-EXEC"}))
                .extracting(execution -> execution.getOrderId() + "/" + execution.getExecId())
                .containsExactlyInAnyOrder(a + "/E1", b + "/E2");
    }

    /**
     * AC-4: n ORDER and n EXECUTION pointers cost one read each, for 5 and for 50. That one delete
     * serves them all is proven by {@code OutboxRelayTest}: Hibernate prepares a row-by-row delete
     * once too, so the count here would not show the difference.
     */
    @ParameterizedTest
    @ValueSource(ints = {5, 50})
    void aBatchReadsAndDeletesInThreeStatements(int each) {
        List<String> orders = new ArrayList<>();
        for (int i = 0; i < each; i++) {
            orders.add(filledOrder(1));
        }
        // The fill's rows only: one ORDER and one EXECUTION pointer per order.
        jdbc.update("delete from outbox where order_version <> 3 or aggregate_type not in ('ORDER', 'EXECUTION')");
        assertThat(outboxRepository.count()).isEqualTo(2L * each);

        Map<OutboxMessage, Object> published = drain();

        assertThat(published).hasSize(2 * each);
        assertThat(SqlCounter.statements(READS_EVENTS)).as("reads of order_events").isEqualTo(1);
        assertThat(SqlCounter.statements(READS_EXECUTIONS)).as("reads of executions").isEqualTo(1);
        assertThat(SqlCounter.statements(DELETES_OUTBOX)).as("deletes of outbox rows").isEqualTo(1);
        assertThat(SqlCounter.statements(UPDATES_OUTBOX)).as("a deleted row is not written again").isZero();
        assertThat(outboxRepository.count()).isZero();
    }

    /**
     * Rows of every kind a fill stages, the OrderExecution's payload row included, leave in one delete:
     * the deleted entities stay managed until the commit, and must not be flushed as updates.
     */
    @Test
    void payloadRowsAreDeletedWithThePointers() {
        String orderId = filledOrder(2);
        // A row staged before SPEC-0047, with the order and the execution as payloads.
        outboxRepository.save(OutboxMessage.builder()
                .aggregateType(OutboxMessage.AggregateType.EXECUTION)
                .messageKey("LEGACY-" + orderId)
                .topic("oms_executions")
                .eventId(eventIdOf(orderId, 3))
                .orderVersion(3)
                .orderPayload(orderRepository.findByOrderId(orderId).orElseThrow())
                .executionPayload(executionRepository.findByOrderIdAndExecId(orderId, "E1").orElseThrow())
                .createdAt(Instant.now())
                .attempts(0)
                .build());
        long staged = outboxRepository.count();
        assertThat(jdbc.queryForObject("select count(*) from outbox where payload is not null", Long.class)).isPositive();

        assertThat(drain()).hasSize((int) staged);

        assertThat(SqlCounter.statements(DELETES_OUTBOX)).isEqualTo(1);
        assertThat(SqlCounter.statements(UPDATES_OUTBOX)).isZero();
        assertThat(outboxRepository.count()).isZero();
    }

    /**
     * What cannot be read fails its own row, never the batch: otherwise the bad row, claimed again in
     * every drain, would stop publication for all orders. An older build meets such rows when it
     * runs against a newer build's data.
     */
    @Test
    void anUnreadableTargetFailsItsOwnRowsOnly() {
        String newerCommand = filledOrder(1);
        String badSnapshot = filledOrder(1);
        String badExecution = filledOrder(1);
        String sound = filledOrder(1);
        var soundOrder = orderRepository.findByOrderId(sound).orElseThrow();
        Object expectedExecution = executionMessageMapper.toExecutionMessageUnderRoot(
                executionRepository.findByOrderIdAndExecId(sound, "E1").orElseThrow(),
                OrderEventAppender.partitionKey(soundOrder), soundOrder.getAccount(), new AppendedEvent(eventIdOf(sound, 3), 3));
        jdbc.update("delete from outbox where order_version <> 3 or aggregate_type not in ('ORDER', 'EXECUTION')");
        jdbc.update("update order_events set event = 'NO_SUCH_EVENT', command = '{\"type\":\"NoSuchCmd\"}' where order_id = ?", newerCommand);
        jdbc.update("update order_events set order_snapshot = jsonb_set(order_snapshot, '{state}', '\"NO_SUCH_STATE\"') where order_id = ?", badSnapshot);
        jdbc.update("update executions set status = 'NO_SUCH_STATUS' where order_id = ?", badExecution);
        try {
            Map<OutboxMessage, Object> published = drain();

            assertThat(published.keySet()).extracting(row -> row.getOrderId() + " " + row.getAggregateType()).containsExactlyInAnyOrder(
                    sound + " ORDER", sound + " EXECUTION", badExecution + " ORDER",
                    // The relay needs the snapshot only; the command and the event name are not read.
                    newerCommand + " ORDER", newerCommand + " EXECUTION");
            // Read again one by one, in the session in which reading them together failed.
            assertThat(published.entrySet()).filteredOn(entry -> entry.getKey().getOrderId().equals(sound)
                            && entry.getKey().getAggregateType() == OutboxMessage.AggregateType.EXECUTION)
                    .singleElement().extracting(Map.Entry::getValue).isEqualTo(expectedExecution);
            assertThat(outboxRepository.findAll()).allSatisfy(row -> assertThat(row.getAttempts()).isEqualTo(1))
                    .extracting(row -> row.getOrderId() + " " + row.getAggregateType())
                    .containsExactlyInAnyOrder(badSnapshot + " ORDER", badSnapshot + " EXECUTION", badExecution + " EXECUTION");
        } finally {
            jdbc.update("update executions set status = 'APPLIED' where order_id = ?", badExecution);
            jdbc.update("delete from order_events where order_id in (?, ?)", newerCommand, badSnapshot);
            jdbc.update("delete from outbox");
        }
    }

    /** AC-5: the length of an order's history costs no statement, and the row's own version is published. */
    @Test
    void anOrderWithManyEventsCostsTheSameStatements() {
        String shortOrder = apply(create("1000")).orderId();
        jdbc.update("delete from outbox");
        plant(shortOrder, 1);
        drain();
        long statementsOfOne = SqlCounter.statements(".*");

        String longOrder = filledOrder(298); // create, accept, 298 fills
        assertThat(jdbc.queryForObject("select count(*) from order_events where order_id = ?", Long.class, longOrder)).isEqualTo(300);
        jdbc.update("delete from outbox");
        plant(longOrder, 150);
        Map<OutboxMessage, Object> published = drain();

        assertThat(SqlCounter.statements(".*")).isEqualTo(statementsOfOne);
        OrderEvent event = orderEventRepository.findByOrderIdOrderByVersionAsc(longOrder).get(149);
        assertThat(published.values()).singleElement()
                .isEqualTo(orderMessageMapper.toOrderMessage(snapshotCodec.decode(event), new AppendedEvent(event.getId(), 150)));
        assertThat(((OrderMessage) published.values().iterator().next()).getVersion()).isEqualTo(150);
    }

    // --- helpers -------------------------------------------------------------------------------

    /** Drains the outbox with a relay of its own and returns each row's published record. */
    private Map<OutboxMessage, Object> drain() {
        Map<OutboxMessage, Object> published = new ConcurrentHashMap<>();
        MessagePublisher publisher = new MessagePublisher(null, null, null, null, null, null) {
            @Override
            public CompletableFuture<SendResult<String, Object>> publishAsync(OutboxMessage message, Object record) {
                published.put(message, record);
                return CompletableFuture.completedFuture(null);
            }
        };
        Leadership leadership = mock(Leadership.class);
        when(leadership.holds(any())).thenReturn(true);
        OutboxDeadLetterPublisher deadLetters = mock(OutboxDeadLetterPublisher.class);
        when(deadLetters.deadLetter(any(), any(), any())).thenReturn(new OutboxDeadLetterPublisher.Outcome.DeadLettered("orders.DLT"));
        OutboxRelay relay = new OutboxRelay(outboxRepository, publisher, outboxPayloads, new SimpleMeterRegistry(), leadership,
                new TransactionTemplate(transactionManager),
                new ErrorPolicyProperties("oms-core", Duration.ofMinutes(2), Duration.ofMillis(500), Duration.ofSeconds(30), 2.0),
                deadLetters, 1_000, 3, 30_000, Clock.systemUTC(), mock(OrderSlaRecorder.class));
        try {
            SqlCounter.reset();
            relay.drainAll();
            return published;
        } finally {
            relay.stop();
        }
    }

    private long eventIdOf(String orderId, long version) {
        return jdbc.queryForObject("select id from order_events where order_id = ? and version = ?", Long.class, orderId, version);
    }

    private void plant(String orderId, long version) {
        outboxRepository.save(OutboxMessage.builder()
                .aggregateType(OutboxMessage.AggregateType.ORDER)
                .messageKey(orderId)
                .orderId(orderId)
                .topic("orders")
                .eventId(eventIdOf(orderId, version))
                .orderVersion(version)
                .createdAt(Instant.now())
                .attempts(0)
                .build());
    }

    /** An accepted order (versions 1 and 2) with this many fills E1, E2, … (versions 3, 4, …). */
    private String filledOrder(int fills) {
        String orderId = apply(create("1000")).orderId();
        apply(new OrderAcceptCmd().orderId(orderId).type("OrderAcceptCmd"));
        for (int fill = 1; fill <= fills; fill++) {
            apply(new ExecutionCreateCmd().type("ExecutionCreateCmd").execution(new Execution().symbol("AAPL")
                    .execId("E" + fill).orderId(orderId).lastQty(BigDecimal.ONE).lastPx(new BigDecimal("170")).execType("F")));
        }
        return orderId;
    }

    private static OrderCreateCmd create(String qty) {
        return new OrderCreateCmd().type("OrderCreateCmd").order(new Order()
                .clOrdId("CL-" + UUID.randomUUID()).sessionId("SES-BATCH").account("ACC-PRJ").symbol("AAPL")
                .side(Side.BUY).ordType(OrdType.LIMIT).price(new BigDecimal("170")).orderQty(new BigDecimal(qty))
                .timeInForce(TimeInForce.DAY));
    }

    private CommandDispatch apply(Command command) {
        CommandDispatch outcome = dispatcher.dispatch(command, CommandOrigin.rest(null, Instant.now()));
        assertThat(outcome).isInstanceOf(CommandDispatch.Applied.class);
        return outcome;
    }
}
