package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.example.common.model.State;
import org.example.common.model.msg.ExecutionCreateCmd;
import org.example.oms.model.CommandOutcome;
import org.example.oms.repository.OrderEventRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import com.jayway.jsonpath.JsonPath;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0136: a command that runs into a row lock held by another session waits for the lock limit,
 * not without end, and the lock timeout is a concurrency failure: retried without a dead letter
 * over Kafka, answered 409 retryable over REST.
 *
 * <p>The context has limits of its own, set through the environment variables an operator would use
 * (lock 500 ms, idle in transaction 4 s), in a database and on a command topic of its own. The lock
 * holder is a plain JDBC connection outside the pool, so it has no limit and holds the lock until
 * the test releases it. Without the lock limit the commands of these tests wait for the holder: the
 * REST calls would not return and the Kafka fill would have no failed attempt.
 */
class LockTimeoutIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final Duration LOCK_TIMEOUT = Duration.ofMillis(500);
    private static final Duration IDLE_LIMIT = Duration.ofSeconds(4);
    /** What a REST caller waits at most: the lock limit plus the time to answer. */
    private static final Duration REST_BOUND = LOCK_TIMEOUT.plusSeconds(2);

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("locktimeout", "commands-lock-timeout");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-lock-timeout");
        registry.add("DB_LOCK_TIMEOUT_MS", () -> String.valueOf(LOCK_TIMEOUT.toMillis()));
        registry.add("DB_IDLE_IN_TRANSACTION_TIMEOUT_MS", () -> String.valueOf(IDLE_LIMIT.toMillis()));
        // The idle limit must be above the relay's drain timeout (DatabaseTimeoutGuard).
        registry.add("OUTBOX_DRAIN_TIMEOUT_MS", () -> "2000");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired OrderEventRepository orderEventRepository;
    @Autowired MeterRegistry meterRegistry;
    @Autowired Environment environment;
    @Autowired TransactionTemplate transactionTemplate;
    @Value("${spring.datasource.url}") String databaseUrl;
    @Value("${kafka.error-policy.retry-for}") Duration retryFor;

    /** AC-1: the values set by environment variable are the sessions' limits. */
    @Test
    void sessionsCarryTheConfiguredLimits() {
        assertThat(jdbc.queryForObject("show lock_timeout", String.class)).isEqualTo("500ms");
        assertThat(jdbc.queryForObject("show idle_in_transaction_session_timeout", String.class)).isEqualTo("4s");
        assertThat(jdbc.queryForObject("show statement_timeout", String.class)).as("not set here: the default").isEqualTo("30s");
    }

    /**
     * AC-8: an instance whose idle limit does not clear the outbox relay's drain timeout does not
     * start, and the failure names both settings and their values. (This class's own context, with an
     * idle limit above the drain timeout, started.)
     */
    @Test
    void startUpFailsWhenTheIdleLimitIsNotAboveTheDrainTimeout() {
        Throwable failure = catchThrowable(() -> SecondInstance.start(environment, Map.of(
                "DB_LOCK_TIMEOUT_MS", "500",
                "DB_IDLE_IN_TRANSACTION_TIMEOUT_MS", "1500",
                "OUTBOX_DRAIN_TIMEOUT_MS", "2000")).close());

        assertThat(failure).as("the instance did not start").isNotNull();
        assertThat(NestedExceptionUtils.getMostSpecificCause(failure))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("oms.database.idle-in-transaction-timeout-ms (1500 ms)")
                .hasMessageContaining("kafka.outbox.drain-timeout-ms (2000 ms)");
    }

    /**
     * AC-2: a fill behind a held order row lock fails attempt after attempt for longer than the error
     * policy's retry window, which would dead-letter any other failure, and is applied once when the
     * lock is released.
     */
    @Test
    void fillBehindAHeldLockIsRetriedAndAppliedOnce() throws Exception {
        String orderId = createLiveOrder();
        double failedBefore = consumed("ExecutionCreateCmd", "failed");
        ExecutionCreateCmd fill = fill(orderId + "-E1", orderId, "10");
        String commandId = fill.getHeader().getCommandId();

        try (Connection holder = lockRow("select order_id from orders where order_id = ? for update", orderId)) {
            send(orderId, fill);

            awaitUntil(() -> outcomes(commandId).size() >= 2, "two failed attempts of the fill");
            Instant firstAttempt = firstAttempt(commandId);
            Await.until("attempts for longer than the retry window", TIMEOUT,
                    () -> Duration.between(firstAttempt, lastAttempt(commandId)).compareTo(retryFor.plusSeconds(1)) > 0);

            assertThat(outcomes(commandId)).as("every attempt failed; none was refused").containsOnly(CommandOutcome.FAILED.name());
            assertThat(reasons(commandId)).allSatisfy(reason -> assertThat(reason).containsIgnoringCase("lock"));
            assertThat(executionCount(orderId)).as("nothing applied while the lock is held").isZero();
            assertThat(deadLetters(orderId)).as("not dead-lettered after the retry window").isEmpty();

            holder.rollback();
        }

        awaitUntil(() -> executionCount(orderId) == 1, "the fill applied after the lock was released");
        assertThat(deadLetters(orderId)).as("no dead letter").isEmpty();
        assertThat(executionCount(orderId)).as("applied exactly once").isEqualTo(1);
        List<String> outcomes = outcomes(commandId);
        assertThat(outcomes.getLast()).isEqualTo(CommandOutcome.APPLIED.name());
        assertThat(outcomes.stream().filter(CommandOutcome.APPLIED.name()::equals)).as("one APPLIED row").hasSize(1);
        assertThat(outcomes).doesNotContain(CommandOutcome.REFUSED.name());
        assertThat(consumed("ExecutionCreateCmd", "failed") - failedBefore).as("counted as failed attempts")
                .isGreaterThanOrEqualTo(2);
    }

    /** AC-3: over REST the caller is told to retry, within the lock limit, and nothing is stored. */
    @Test
    void restAnswers409RetryableWhileTheLockIsHeld() throws Exception {
        String orderId = createLiveOrder();
        int events = events(orderId);
        String cancel = "{\"type\":\"OrderCancelRequestCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"version\":\"1.0.0\",\"orderId\":\"" + orderId + "\"}";

        try (Connection holder = lockRow("select order_id from orders where order_id = ? for update", orderId)) {
            assertRetryable(execute(fillJson(orderId + "-R1", orderId)), "fill");
            assertRetryable(execute(cancel), "cancel request");

            assertThat(executionCount(orderId)).as("no execution").isZero();
            assertThat(events(orderId)).as("no event").isEqualTo(events);
            assertThat(state(orderId)).isEqualTo(State.LIVE);

            holder.rollback();
        }

        assertThat(execute(fillJson(orderId + "-R1", orderId)).answer().getStatus()).as("the fill, retried").isBetween(200, 299);
        assertThat(executionCount(orderId)).isEqualTo(1);
        assertThat(execute(cancel).answer().getStatus()).as("the cancel request, retried").isBetween(200, 299);
        assertThat(events(orderId)).as("both stored their events").isEqualTo(events + 2);
    }

    /**
     * A lock wait that only shows when the command's changes are written at the end: a projection
     * rebuild holds the projection table in EXCLUSIVE mode, which lets a fill read it but not insert
     * its row. That lock timeout is a concurrency failure like the one on the order's row: 409
     * retryable over REST, and over Kafka retried past the retry window without a dead letter.
     */
    @Test
    void fillDuringAProjectionRebuildIsRetriedNotDeadLettered() throws Exception {
        String orderId = createLiveOrder();
        ExecutionCreateCmd fill = fill(orderId + "-E1", orderId, "10");
        String commandId = fill.getHeader().getCommandId();

        try (Connection rebuild = DriverManager.getConnection(databaseUrl, postgres.getUsername(), postgres.getPassword())) {
            rebuild.setAutoCommit(false);
            try (java.sql.Statement lock = rebuild.createStatement()) {
                lock.execute("lock table order_execution_projection in exclusive mode");
            }

            assertRetryable(execute(fillJson(orderId + "-R1", orderId)), "fill over REST");
            assertThat(executionCount(orderId)).as("no execution").isZero();

            send(orderId, fill);
            awaitUntil(() -> outcomes(commandId).size() >= 2, "two failed attempts of the fill");
            Instant firstAttempt = firstAttempt(commandId);
            Await.until("attempts for longer than the retry window", TIMEOUT,
                    () -> Duration.between(firstAttempt, lastAttempt(commandId)).compareTo(retryFor.plusSeconds(1)) > 0);
            assertThat(outcomes(commandId)).containsOnly(CommandOutcome.FAILED.name());
            assertThat(executionCount(orderId)).as("nothing applied during the rebuild").isZero();
            assertThat(deadLetters(orderId)).as("not dead-lettered after the retry window").isEmpty();

            rebuild.rollback();
        }

        awaitUntil(() -> executionCount(orderId) == 1, "the fill applied after the rebuild");
        assertThat(deadLetters(orderId)).as("no dead letter").isEmpty();
        assertThat(executionCount(orderId)).as("applied exactly once").isEqualTo(1);
        assertThat(outcomes(commandId).stream().filter(CommandOutcome.APPLIED.name()::equals)).as("one APPLIED row").hasSize(1);
    }

    /**
     * AC-4: the account limit row, which every create of the account locks. Over REST the caller is
     * told to retry; over Kafka the create is retried for longer than the retry window and stored once.
     */
    @Test
    void createBehindALockedAccountLimit() throws Exception {
        String account = ReferenceDataFixtures.accountWithLimits(jdbc, "ACC-LT-" + UUID.randomUUID(),
                new BigDecimal("1000000"), new BigDecimal("1000000000"), new BigDecimal("1000000000000"), "USD");
        String restClOrdId = "CL-LT-" + UUID.randomUUID();
        String kafkaClOrdId = "CL-LT-" + UUID.randomUUID();
        String create = "{\"type\":\"OrderCreateCmd\",\"version\":\"1.0.0\",\"order\":{"
                + "\"sessionId\":\"SES-LT\",\"clOrdId\":\"" + restClOrdId + "\",\"account\":\"" + account + "\","
                + "\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"orderQty\":100,\"price\":170,"
                + "\"timeInForce\":\"DAY\"}}";
        var header = TestCommands.header();
        String commandId = header.getCommandId();
        var kafkaCreate = new org.example.common.model.msg.OrderCreateCmd(header, org.example.common.model.msg.Order.newBuilder()
                .setClOrdId(kafkaClOrdId)
                .setSessionId("SES-LT")
                .setAccount(account)
                .setSymbol("AAPL")
                .setSide(org.example.common.model.msg.Side.BUY)
                .setOrdType(org.example.common.model.msg.OrdType.LIMIT)
                .setPrice(new BigDecimal("170.00000000"))
                .setOrderQty(new BigDecimal("100.00000000"))
                .build());

        try (Connection holder = lockRow("select account from account_limit where account = ? for update", account)) {
            assertRetryable(execute(create), "create");
            assertThat(orders(restClOrdId)).as("no order").isZero();

            send(kafkaClOrdId, kafkaCreate);
            awaitUntil(() -> outcomes(commandId).size() >= 2, "two failed attempts of the create");
            Instant firstAttempt = firstAttempt(commandId);
            Await.until("attempts for longer than the retry window", TIMEOUT,
                    () -> Duration.between(firstAttempt, lastAttempt(commandId)).compareTo(retryFor.plusSeconds(1)) > 0);

            assertThat(outcomes(commandId)).containsOnly(CommandOutcome.FAILED.name());
            assertThat(reasons(commandId)).allSatisfy(reason -> assertThat(reason).containsIgnoringCase("lock"));
            assertThat(orders(kafkaClOrdId)).as("no order while the lock is held").isZero();
            assertThat(deadLetters(kafkaClOrdId)).as("not dead-lettered after the retry window").isEmpty();

            holder.rollback();
        }

        awaitUntil(() -> orders(kafkaClOrdId) == 1, "the create stored after the lock was released");
        assertThat(deadLetters(kafkaClOrdId)).as("no dead letter").isEmpty();
        assertThat(orders(kafkaClOrdId)).as("exactly one order").isEqualTo(1);
        assertThat(outcomes(commandId).stream().filter(CommandOutcome.APPLIED.name()::equals)).as("one APPLIED row").hasSize(1);
        assertThat(execute(create).answer().getStatus()).as("the REST create, retried").isBetween(200, 299);
        assertThat(orders(restClOrdId)).isEqualTo(1);
    }

    /**
     * AC-6: a pooled session that holds an order's row lock and then sends nothing is ended by
     * PostgreSQL after the idle limit, which releases the lock; the fill that arrived meanwhile is
     * applied once. Without the idle limit the fill would be retried for as long as the session lives.
     */
    @Test
    void idleSessionIsEndedAndTheCommandBehindItApplies() throws Exception {
        String orderId = createLiveOrder();
        ExecutionCreateCmd fill = fill(orderId + "-E1", orderId, "10");
        String commandId = fill.getHeader().getCommandId();
        AtomicInteger backend = new AtomicInteger();
        AtomicReference<Throwable> holderFailure = new AtomicReference<>();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    backend.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                    orderRepository.findLockedByOrderId(orderId).orElseThrow();
                    locked.countDown();
                    try {
                        // Idle in its transaction, holding the row lock, as a stuck caller would be.
                        done.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            } catch (Throwable e) {
                holderFailure.set(e);
            }
        }, "idle-lock-holder");
        holder.start();
        try {
            assertThat(locked.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)).as("the holder locked the order").isTrue();
            long lockedAt = System.nanoTime();

            send(orderId, fill);
            Await.until("PostgreSQL ended the idle session", TIMEOUT, () -> sessions(backend.get()) == 0);
            Duration endedAfter = Duration.ofNanos(System.nanoTime() - lockedAt);
            assertThat(endedAfter).as("ended at the idle limit, not before and not much later")
                    .isBetween(IDLE_LIMIT.minusMillis(500), IDLE_LIMIT.plusSeconds(3));

            awaitUntil(() -> executionCount(orderId) == 1, "the fill applied once the session was ended");
        } finally {
            done.countDown();
            holder.join(TIMEOUT.toMillis());
        }

        assertThat(holderFailure.get()).as("the holder's transaction could not commit: its session is gone").isNotNull();
        assertThat(deadLetters(orderId)).as("no dead letter").isEmpty();
        assertThat(executionCount(orderId)).as("applied exactly once").isEqualTo(1);
        List<String> outcomes = outcomes(commandId);
        assertThat(outcomes.getLast()).isEqualTo(CommandOutcome.APPLIED.name());
        assertThat(outcomes.stream().filter(CommandOutcome.APPLIED.name()::equals)).as("one APPLIED row").hasSize(1);
        assertThat(outcomes).as("it waited behind the lock first").contains(CommandOutcome.FAILED.name());
        assertThat(jdbc.queryForObject("select 1", Integer.class)).as("the pool replaced the ended connection").isEqualTo(1);
    }

    // --- helpers -------------------------------------------------------------------------------

    private int orders(String clOrdId) {
        return jdbc.queryForObject("select count(*) from orders where cl_ord_id = ?", Integer.class, clOrdId);
    }

    /** How many sessions the database has with this backend process id: 1 while it lives, then 0. */
    private int sessions(int backendPid) {
        return jdbc.queryForObject("select count(*) from pg_stat_activity where pid = ?", Integer.class, backendPid);
    }

    /** A session outside the pool, without any limit, holding the lock of the row the query selects. */
    private Connection lockRow(String selectForUpdate, String key) throws SQLException {
        Connection holder = DriverManager.getConnection(databaseUrl, postgres.getUsername(), postgres.getPassword());
        holder.setAutoCommit(false);
        try (PreparedStatement lock = holder.prepareStatement(selectForUpdate)) {
            lock.setString(1, key);
            assertThat(lock.executeQuery().next()).as("the row to lock exists: " + key).isTrue();
        }
        return holder;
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

    private static void assertRetryable(Timed timed, String what) throws Exception {
        String body = timed.answer().getContentAsString();
        assertThat(timed.answer().getStatus()).as(what + ": " + body).isEqualTo(409);
        assertThat(JsonPath.<String>read(body, "$.type")).isEqualTo("urn:oms:error:concurrent-modification");
        assertThat(JsonPath.<Boolean>read(body, "$.retryable")).isTrue();
        assertThat(timed.took()).as(what + " answered within the lock limit").isLessThan(REST_BOUND);
    }

    private static String fillJson(String execId, String orderId) {
        return "{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"version\":\"1.0.0\",\"execution\":{"
                + "\"symbol\":\"AAPL\",\"execId\":\"" + execId + "\",\"orderId\":\"" + orderId + "\","
                + "\"lastQty\":10,\"lastPx\":170,\"execType\":\"F\",\"lastMkt\":\"XSIM\"}}";
    }

    private int events(String orderId) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size();
    }

    /** The command's rows in the command log, oldest first. */
    private List<String> outcomes(String commandId) {
        return jdbc.queryForList("select outcome from command_log where command_id = ? order by received_at, id", String.class, commandId);
    }

    private List<String> reasons(String commandId) {
        return jdbc.queryForList("select reason from command_log where command_id = ? and outcome = 'FAILED'", String.class, commandId);
    }

    private Instant firstAttempt(String commandId) {
        return jdbc.queryForObject("select min(logged_at) from command_log where command_id = ?", java.sql.Timestamp.class, commandId).toInstant();
    }

    private Instant lastAttempt(String commandId) {
        return jdbc.queryForObject("select max(logged_at) from command_log where command_id = ?", java.sql.Timestamp.class, commandId).toInstant();
    }

    private double consumed(String type, String outcome) {
        var counter = meterRegistry.find("oms.commands.consumed").tag("type", type).tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }

    /**
     * The key's records on the command dead-letter topic: reads to the topic's end and watches for
     * {@link TestWindows#QUIET} more.
     */
    private List<ConsumerRecord<String, byte[]>> deadLetters(String key) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-lock-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(commandTopic + ".oms-core.DLT"));
            TestWindows.QuietWatch watch = new TestWindows.QuietWatch(consumer, TestWindows.QUIET);
            do {
                for (var record : consumer.poll(Duration.ofMillis(250))) {
                    if (key.equals(record.key())) {
                        found.add(record);
                    }
                }
            } while (watch.keepReading());
        }
        return found;
    }
}
