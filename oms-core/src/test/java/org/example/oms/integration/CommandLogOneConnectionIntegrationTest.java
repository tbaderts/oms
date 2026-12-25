package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.example.common.model.msg.OrderCancelRequestCmd;
import org.example.oms.model.CommandOutcome;
import org.example.oms.service.commandlog.CommandLogWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.jayway.jsonpath.JsonPath;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0137: a refused or failed command uses one database connection, not two. Its REFUSED or
 * FAILED row is written after its transaction has ended, when the order is no longer locked.
 *
 * <p>The pool here has exactly one connection, in a database and on a command topic of its own. A
 * dispatcher that wrote the row while the command's transaction still held its connection would
 * wait for a second one until the connection timeout (2 s here), and the row would be lost and
 * counted in {@code oms.command_log.write_failures}.
 *
 * <p>The command-log writer is a spy. When it is called for an order the test watches, it checks,
 * before writing, that the calling thread has no transaction open and that another session can lock
 * the order's row at once ({@code FOR UPDATE NOWAIT}). The check runs on a connection outside the
 * pool, which the command could still be holding.
 */
class CommandLogOneConnectionIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final Duration CONNECTION_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration LOCK_TIMEOUT = Duration.ofMillis(500);

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("onepool", "commands-one-pool");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-one-pool");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "1");
        registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
        registry.add("DB_CONNECTION_TIMEOUT_MS", () -> String.valueOf(CONNECTION_TIMEOUT.toMillis()));
        registry.add("DB_LOCK_TIMEOUT_MS", () -> String.valueOf(LOCK_TIMEOUT.toMillis()));
    }

    @MockitoSpyBean CommandLogWriter commandLog;
    @Autowired JdbcTemplate jdbc;
    @Autowired MeterRegistry meterRegistry;
    @Value("${spring.datasource.url}") String databaseUrl;

    /** What the spy saw when it was asked to write a row for a watched order, by command id. */
    private final Map<String, Probe> probes = new ConcurrentHashMap<>();
    private final Map<String, Boolean> watched = new ConcurrentHashMap<>();

    private record Probe(String outcome, boolean transactionActive, String lockAttempt) {
    }

    @BeforeEach
    void watchTheWrites() {
        doAnswer(invocation -> {
            probe(CommandOutcome.REFUSED, invocation.getArgument(0), invocation.getArgument(2));
            return invocation.callRealMethod();
        }).when(commandLog).refused(any(), any(), any(), any());
        doAnswer(invocation -> {
            probe(CommandOutcome.FAILED, invocation.getArgument(0), invocation.getArgument(2));
            return invocation.callRealMethod();
        }).when(commandLog).failed(any(), any(), any(), any());
    }

    /**
     * AC-1: a refused REST command (an accept for an order that is already LIVE) answers its refusal
     * at once and its REFUSED row is written. The refusal is the rules' answer, which does not depend
     * on the pool: its message carries the row's reason.
     */
    @Test
    void refusedRestCommandIsLoggedOnOneConnection() throws Exception {
        String orderId = createLiveOrder();
        double failuresBefore = writeFailures();
        String commandId = "A-" + UUID.randomUUID();

        Timed refused = execute("{\"type\":\"OrderAcceptCmd\",\"version\":\"1.0.0\",\"orderId\":\"" + orderId
                + "\",\"commandId\":\"" + commandId + "\"}");

        String body = refused.answer().getContentAsString();
        assertThat(refused.answer().getStatus()).as(body).isEqualTo(400);
        assertThat(refused.took()).as("no wait for a second connection").isLessThan(Duration.ofSeconds(2));
        assertThat(outcomes(commandId)).containsExactly(CommandOutcome.REFUSED.name());
        String reason = jdbc.queryForObject("select reason from command_log where command_id = ?", String.class, commandId);
        assertThat(reason).containsIgnoringCase("accept");
        assertThat(JsonPath.<String>read(body, "$.message")).as("the answer gives the rules' reason").contains(reason);
        assertThat(writeFailures()).as("the row was written").isEqualTo(failuresBefore);
    }

    /** AC-1 over Kafka: the refused command is acknowledged and logged once. */
    @Test
    void refusedKafkaCommandIsLoggedOnOneConnection() throws Exception {
        String orderId = createLiveOrder();
        double failuresBefore = writeFailures();
        String refusedId = "CR-REF-" + UUID.randomUUID();
        send(orderId, new OrderCancelRequestCmd(TestCommands.header(), orderId));
        awaitUntil(() -> jdbc.queryForObject("select count(*) from command_log where order_id = ? and type = 'OrderCancelRequestCmd'",
                Integer.class, orderId) == 1, "the first cancel request applied");
        double refusedBefore = refusedConsumed();

        send(orderId, new OrderCancelRequestCmd(TestCommands.header(refusedId), orderId));

        awaitUntil(() -> !outcomes(refusedId).isEmpty(), "the refused request's row");
        awaitUntil(() -> refusedConsumed() > refusedBefore, "the refusal counted as acknowledged");
        Thread.sleep(TestWindows.QUIET.toMillis());
        assertThat(outcomes(refusedId)).as("one attempt: acknowledged, not retried").containsExactly(CommandOutcome.REFUSED.name());
        assertThat(refusedConsumed()).as("counted refused once").isEqualTo(refusedBefore + 1);
        assertThat(writeFailures()).as("the row was written").isEqualTo(failuresBefore);
    }

    /** AC-2: a REST fill that fails on a held lock answers 409 retryable and its FAILED row is written. */
    @Test
    void failedRestCommandIsLoggedOnOneConnection() throws Exception {
        String orderId = createLiveOrder();
        double failuresBefore = writeFailures();
        String commandId = "F-" + UUID.randomUUID();

        Timed failed;
        try (Connection holder = outside()) {
            lockRow(holder, orderId);
            failed = execute(fillJson(orderId + "-E1", orderId, commandId));
            holder.rollback();
        }

        String body = failed.answer().getContentAsString();
        assertThat(failed.answer().getStatus()).as(body).isEqualTo(409);
        assertThat(JsonPath.<Boolean>read(body, "$.retryable")).isTrue();
        assertThat(failed.took()).as("lock limit, then no wait for a second connection").isLessThan(LOCK_TIMEOUT.plusSeconds(2));
        assertThat(outcomes(commandId)).containsExactly(CommandOutcome.FAILED.name());
        assertThat(jdbc.queryForObject("select reason from command_log where command_id = ?", String.class, commandId))
                .containsIgnoringCase("lock");
        assertThat(executionCount(orderId)).as("nothing applied").isZero();
        assertThat(writeFailures()).as("the row was written").isEqualTo(failuresBefore);
    }

    /**
     * AC-3: when the REFUSED or FAILED row is written, the command's transaction has ended and the
     * order is unlocked. A refused REST command, a refused Kafka command, and a REST fill that locked
     * its order and then failed at the flush, behind a lock on the projection table.
     */
    @Test
    void orderIsUnlockedWhenTheRowIsWritten() throws Exception {
        String restOrder = createLiveOrder();
        execute(cancelRequest(restOrder, "C-" + UUID.randomUUID()));
        String refusedRest = "C-" + UUID.randomUUID();
        watched.put(restOrder, true);
        execute(cancelRequest(restOrder, refusedRest));

        String kafkaOrder = createLiveOrder();
        String refusedKafka = "CR-REF-" + UUID.randomUUID();
        watched.put(kafkaOrder, true);
        send(kafkaOrder, new OrderCancelRequestCmd(TestCommands.header(), kafkaOrder));
        send(kafkaOrder, new OrderCancelRequestCmd(TestCommands.header(refusedKafka), kafkaOrder));
        awaitUntil(() -> probes.containsKey(refusedKafka), "the refused Kafka command's row");

        String fillOrder = createLiveOrder();
        String failedFill = "F-" + UUID.randomUUID();
        watched.put(fillOrder, true);
        try (Connection rebuild = outside()) {
            try (Statement lock = rebuild.createStatement()) {
                lock.execute("lock table order_execution_projection in exclusive mode");
            }
            assertThat(execute(fillJson(fillOrder + "-E1", fillOrder, failedFill)).answer().getStatus()).isEqualTo(409);
            rebuild.rollback();
        }

        assertThat(probes.get(refusedRest)).isEqualTo(new Probe(CommandOutcome.REFUSED.name(), false, "locked"));
        assertThat(probes.get(refusedKafka)).isEqualTo(new Probe(CommandOutcome.REFUSED.name(), false, "locked"));
        assertThat(probes.get(failedFill)).isEqualTo(new Probe(CommandOutcome.FAILED.name(), false, "locked"));
    }

    /**
     * SPEC-0146: an operator redrives when things are wrong, so the redrive's row must not need a second
     * connection either, whether the message was released or not found.
     */
    @Test
    void anOutboxRedriveIsLoggedOnOneConnection() throws Exception {
        double failuresBefore = writeFailures();
        String orderId = "O-ONE-" + UUID.randomUUID();
        Long id = jdbc.queryForObject("insert into outbox (id, aggregate_type, aggregate_id, order_id, topic, aggregate_version, "
                + "created_at, attempts, parked_at, dead_letter_topic) values (nextval('outbox_seq'), 'ORDER', ?, ?, 'orders', 2, "
                + "now(), 1, now(), 'orders.oms-core.DLT') returning id", Long.class, orderId, orderId);
        long start = System.nanoTime();
        try {
            assertThat(redrive(id)).isEqualTo(202);
            assertThat(redrive(987_654_321_000L)).isEqualTo(404);
        } finally {
            jdbc.update("delete from outbox where id = ?", id);
        }

        assertThat(Duration.ofNanos(System.nanoTime() - start)).as("no wait for a second connection").isLessThan(CONNECTION_TIMEOUT);
        assertThat(jdbc.queryForList("select outcome from command_log where source = 'REDRIVE' and order_id = ?", String.class, orderId))
                .containsExactly("APPLIED");
        assertThat(jdbc.queryForObject("select count(*) from command_log where reason = 'NOT_FOUND outbox/987654321000'", Integer.class))
                .isEqualTo(1);
        assertThat(writeFailures()).as("the rows were written").isEqualTo(failuresBefore);
    }

    // -- helpers --

    private int redrive(long id) throws Exception {
        return mockMvc().perform(
                post("/api/command/admin/outbox/messages/{id}/redrive", id)).andReturn().getResponse().getStatus();
    }

    private void probe(CommandOutcome outcome, org.example.common.model.cmd.Command command, String orderId) {
        if (orderId == null || !watched.containsKey(orderId)) {
            return;
        }
        boolean active = TransactionSynchronizationManager.isActualTransactionActive();
        String lockAttempt;
        try (Connection probe = outside()) {
            lockAttempt = lockRow(probe, orderId, " nowait") ? "locked" : "not found";
            probe.rollback();
        } catch (SQLException e) {
            lockAttempt = "refused: " + e.getSQLState() + " " + e.getMessage();
        }
        probes.put(command.getCommandId(), new Probe(outcome.name(), active, lockAttempt));
    }

    private Connection outside() throws SQLException {
        Connection connection = DriverManager.getConnection(databaseUrl, postgres.getUsername(), postgres.getPassword());
        connection.setAutoCommit(false);
        return connection;
    }

    private static void lockRow(Connection connection, String orderId) throws SQLException {
        assertThat(lockRow(connection, orderId, "")).as("the order to lock exists").isTrue();
    }

    private static boolean lockRow(Connection connection, String orderId, String mode) throws SQLException {
        try (PreparedStatement lock = connection.prepareStatement("select order_id from orders where order_id = ? for update" + mode)) {
            lock.setString(1, orderId);
            return lock.executeQuery().next();
        }
    }

    private record Timed(MockHttpServletResponse answer, Duration took) {
    }

    private Timed execute(String json) throws Exception {
        long started = System.nanoTime();
        MockHttpServletResponse answer = mockMvc()
                .perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(json))
                .andReturn().getResponse();
        return new Timed(answer, Duration.ofNanos(System.nanoTime() - started));
    }

    private static String cancelRequest(String orderId, String commandId) {
        return "{\"type\":\"OrderCancelRequestCmd\",\"version\":\"1.0.0\",\"orderId\":\"" + orderId
                + "\",\"commandId\":\"" + commandId + "\"}";
    }

    private static String fillJson(String execId, String orderId, String commandId) {
        return "{\"type\":\"ExecutionCreateCmd\",\"version\":\"1.0.0\",\"commandId\":\"" + commandId + "\",\"execution\":{"
                + "\"symbol\":\"AAPL\",\"execId\":\"" + execId + "\",\"orderId\":\"" + orderId + "\","
                + "\"lastQty\":10,\"lastPx\":170,\"execType\":\"F\",\"lastMkt\":\"XSIM\"}}";
    }

    private List<String> outcomes(String commandId) {
        return jdbc.queryForList("select outcome from command_log where command_id = ? order by received_at, id", String.class, commandId);
    }

    private double refusedConsumed() {
        var counter = meterRegistry.find("oms.commands.consumed").tag("type", "OrderCancelRequestCmd").tag("outcome", "refused").counter();
        return counter == null ? 0.0 : counter.count();
    }

    private double writeFailures() {
        return meterRegistry.counter("oms.command_log.write_failures").count();
    }
}
