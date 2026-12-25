package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.example.common.model.msg.ExecutionCreateCmd;
import org.example.kafka.errors.ErrorClassifier;
import org.example.oms.model.CommandOutcome;
import org.example.oms.projection.Projection;
import org.example.oms.projection.ProjectionContext;
import org.example.oms.projection.ProjectionRebuilder;
import org.example.oms.projection.StagedMessage;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.service.eventlog.OrderSnapshotCodec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.zaxxer.hikari.HikariDataSource;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;

/**
 * SPEC-0136: a statement that runs longer than the statement limit is cancelled, and a caller that
 * gets no connection from the pool fails after the connection timeout instead of after 30 seconds.
 * Both are ordinary failures: retried over Kafka within the error policy's window, 5xx over REST.
 *
 * <p>The context has limits of its own (statement 1 s, connection 500 ms, a pool of six) in a
 * database and on a command topic of its own.
 */
class PoolAndStatementTimeoutIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final Duration STATEMENT_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration CONNECTION_TIMEOUT = Duration.ofMillis(500);
    private static final int POOL_SIZE = 6;
    private static final String CANCELLED = "57014";

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("pooltimeout", "commands-pool-timeout");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-pool-timeout");
        // The lock limit must stay below the statement limit (DatabaseTimeoutGuard).
        registry.add("DB_LOCK_TIMEOUT_MS", () -> "500");
        registry.add("DB_STATEMENT_TIMEOUT_MS", () -> String.valueOf(STATEMENT_TIMEOUT.toMillis()));
        registry.add("DB_CONNECTION_TIMEOUT_MS", () -> String.valueOf(CONNECTION_TIMEOUT.toMillis()));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> String.valueOf(POOL_SIZE));
    }

    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired MeterRegistry meterRegistry;
    @Autowired OrderEventRepository orderEventRepository;
    @Autowired OrderSnapshotCodec snapshotCodec;
    @Autowired liquibase.integration.spring.SpringLiquibase liquibase;

    /** AC-1: the values set by environment variable are the pool's limits. */
    @Test
    void poolCarriesTheConfiguredLimits() throws SQLException {
        assertThat(jdbc.queryForObject("show statement_timeout", String.class)).isEqualTo("1s");
        assertThat(jdbc.queryForObject("show lock_timeout", String.class)).isEqualTo("500ms");
        assertThat(dataSource.unwrap(HikariDataSource.class).getConnectionTimeout()).isEqualTo(CONNECTION_TIMEOUT.toMillis());
    }

    /**
     * AC-5: PostgreSQL cancels the statement (SQLSTATE 57014). Through JdbcTemplate and through a JPA
     * repository it surfaces as Spring's query timeout, the connection is usable afterwards, and the
     * Kafka error policy classifies it as retryable.
     */
    @Test
    void statementOverTheLimitIsCancelled() {
        long started = System.nanoTime();
        Throwable overJdbc = catchThrowable(() -> jdbc.queryForObject("select pg_sleep(5)", Object.class));
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(overJdbc).isInstanceOf(org.springframework.dao.QueryTimeoutException.class);
        assertThat(sqlState(overJdbc)).isEqualTo(CANCELLED);
        assertThat(took).as("cancelled at the limit").isBetween(STATEMENT_TIMEOUT.minusMillis(200), STATEMENT_TIMEOUT.plusSeconds(2));
        assertThat(ErrorClassifier.isRetryable(overJdbc)).as("retried, not dead-lettered at once").isTrue();

        Throwable overJpa = catchThrowable(() -> transactionTemplate.executeWithoutResult(
                status -> entityManager.createNativeQuery("select pg_sleep(5)").getSingleResult()));

        // Inside a transaction Hibernate reports it as a plain PersistenceException, because PostgreSQL
        // has aborted the transaction; Spring's translation, which repositories apply, names it.
        assertThat(overJpa).isInstanceOf(jakarta.persistence.PersistenceException.class)
                .hasCauseInstanceOf(org.hibernate.QueryTimeoutException.class);
        assertThat(sqlState(overJpa)).isEqualTo(CANCELLED);
        assertThat(ErrorClassifier.isRetryable(overJpa)).isTrue();
        RuntimeException translated = ((JpaTransactionManager) transactionManager).getJpaDialect()
                .translateExceptionIfPossible((RuntimeException) overJpa);
        assertThat(translated).isInstanceOf(org.springframework.dao.QueryTimeoutException.class);
        assertThat(ErrorClassifier.isRetryable(translated)).isTrue();

        assertThat(jdbc.queryForObject("select 1", Integer.class)).as("the connections are usable afterwards").isEqualTo(1);
        Object overJpaAgain = transactionTemplate.execute(status -> entityManager.createNativeQuery("select 1").getSingleResult());
        assertThat(overJpaAgain).isEqualTo(1);
    }

    /**
     * AC-7: with every connection of the pool taken, a REST command fails after the connection timeout
     * and a Kafka command is retried and applied once when connections are back. Nothing waits for the
     * pool a second time to log the failure: the command never got as far as a transaction.
     */
    @Test
    void noConnectionFailsFastAndIsRetried() throws Exception {
        String orderId = createLiveOrder();
        double logFailuresBefore = count("oms.command_log.write_failures");
        ExecutionCreateCmd fill = fill(orderId + "-E1", orderId, "10");
        String commandId = fill.getHeader().getCommandId();
        List<Connection> taken = new ArrayList<>();
        try {
            takeEveryConnection(taken);

            long started = System.nanoTime();
            var result = mockMvc()
                    .perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"version\":\"1.0.0\",\"execution\":{"
                                    + "\"symbol\":\"AAPL\",\"execId\":\"" + orderId + "-R1\",\"orderId\":\"" + orderId + "\","
                                    + "\"lastQty\":10,\"lastPx\":170,\"execType\":\"F\",\"lastMkt\":\"XSIM\"}}"))
                    .andReturn();
            MockHttpServletResponse answer = result.getResponse();
            Duration took = Duration.ofNanos(System.nanoTime() - started);
            assertThat(answer.getStatus()).as(answer.getContentAsString()).isBetween(500, 599);
            assertThat(result.getResolvedException()).as("the 5xx is the pool's timeout, before the command began")
                    .isInstanceOf(org.springframework.transaction.CannotCreateTransactionException.class)
                    .hasRootCauseInstanceOf(SQLTransientConnectionException.class);
            assertThat(took).as("answered at the connection timeout, with no second wait for the pool (SPEC-0137)").isLessThan(CONNECTION_TIMEOUT.plusSeconds(1));

            double failedBefore = consumed("ExecutionCreateCmd", "failed");
            send(orderId, fill);
            awaitUntil(() -> consumed("ExecutionCreateCmd", "failed") > failedBefore, "a failed attempt of the fill");
        } finally {
            for (Connection connection : taken) {
                connection.close();
            }
        }

        awaitUntil(() -> executionCount(orderId) == 1, "the fill applied once connections were back");
        assertThat(deadLetters(orderId)).as("no dead letter").isEmpty();
        assertThat(executionCount(orderId)).as("applied exactly once; the REST fill stored nothing").isEqualTo(1);
        assertThat(outcomes(commandId)).as("one APPLIED row; a failed attempt had no connection to log itself with")
                .containsExactly(CommandOutcome.APPLIED.name());
        assertThat(count("oms.command_log.write_failures")).as("no second wait for the pool to log a failure")
                .isEqualTo(logFailuresBefore);
    }

    /**
     * AC-9: Liquibase does not migrate on the pool. Its connection has no statement limit, so a
     * migration statement that takes longer than the pool's limit of one second completes, and it
     * keeps the lock limit.
     */
    @Test
    void migrationsHaveNoStatementLimit() throws SQLException {
        DataSource migration = liquibase.getDataSource();
        assertThat(migration).as("not the pool").isNotSameAs(dataSource);

        try (Connection connection = migration.getConnection(); java.sql.Statement statement = connection.createStatement()) {
            assertThat(shown(statement, "statement_timeout")).isEqualTo("0");
            assertThat(shown(statement, "idle_in_transaction_session_timeout")).isEqualTo("0");
            assertThat(shown(statement, "lock_timeout")).as("the lock limit is kept").isEqualTo("500ms");

            long started = System.nanoTime();
            statement.execute("select pg_sleep(1.5)");
            assertThat(Duration.ofNanos(System.nanoTime() - started)).as("ran past the pool's statement limit")
                    .isGreaterThan(STATEMENT_TIMEOUT);
        }
    }

    /**
     * A projection rebuild reads whole tables, so it lifts the statement limit for its own
     * transaction (the lock limit stays). Here a rebuild whose last step takes 1.5 s completes under
     * the pool's limit of one second, and every connection of the pool has its limit afterwards.
     */
    @Test
    void rebuildIsNotCancelledByTheStatementLimit() throws SQLException {
        Projection slow = new Projection() {
            @Override
            public String name() {
                return "slow";
            }

            @Override
            public String table() {
                return "order_execution_projection";
            }

            @Override
            public List<StagedMessage> project(ProjectionContext context) {
                return List.of();
            }

            @Override
            public void retainOnly(java.util.Set<Fill> fills) {
                entityManager.createNativeQuery("select 1 from pg_sleep(1.5)").getSingleResult();
            }
        };
        ProjectionRebuilder rebuilder = new ProjectionRebuilder(
                List.of(slow), orderEventRepository, executionRepository, entityManager, meterRegistry, snapshotCodec);

        long started = System.nanoTime();
        transactionTemplate.executeWithoutResult(status -> rebuilder.rebuild("slow"));

        assertThat(Duration.ofNanos(System.nanoTime() - started)).as("ran past the statement limit").isGreaterThan(STATEMENT_TIMEOUT);
        List<Connection> pool = new ArrayList<>();
        try {
            takeEveryConnection(pool);
            for (Connection connection : pool) {
                try (java.sql.Statement statement = connection.createStatement()) {
                    assertThat(shown(statement, "statement_timeout")).as("the limit is back on the pool").isEqualTo("1s");
                }
            }
        } finally {
            for (Connection connection : pool) {
                connection.close();
            }
        }
    }

    // --- helpers -------------------------------------------------------------------------------

    private static String shown(java.sql.Statement statement, String setting) throws SQLException {
        try (java.sql.ResultSet shown = statement.executeQuery("show " + setting)) {
            shown.next();
            return shown.getString(1);
        }
    }

    /**
     * Borrows from the pool until the test holds all of it. A timeout on the way only means a
     * background thread (the relay's poll) had one for a moment; it is asked again.
     */
    private void takeEveryConnection(List<Connection> taken) throws SQLException {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (taken.size() < POOL_SIZE) {
            try {
                taken.add(dataSource.getConnection());
            } catch (SQLTransientConnectionException notYet) {
                if (System.nanoTime() > deadline) {
                    throw new AssertionError("could not take the whole pool: holding " + taken.size(), notYet);
                }
            }
        }
        assertThat(dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getIdleConnections())
                .as("nothing left in the pool").isZero();
    }

    private static String sqlState(Throwable failure) {
        Throwable root = NestedExceptionUtils.getMostSpecificCause(failure);
        return root instanceof SQLException sql ? sql.getSQLState() : null;
    }

    private List<String> outcomes(String commandId) {
        return jdbc.queryForList("select outcome from command_log where command_id = ? order by received_at, id", String.class, commandId);
    }

    private double consumed(String type, String outcome) {
        var counter = meterRegistry.find("oms.commands.consumed").tag("type", type).tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private double count(String counterName) {
        var counter = meterRegistry.find(counterName).counter();
        return counter == null ? 0.0 : counter.count();
    }

    /**
     * The key's records on the command dead-letter topic: reads to the topic's end and watches for
     * {@link TestWindows#QUIET} more.
     */
    private List<ConsumerRecord<String, byte[]>> deadLetters(String key) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-pool-" + UUID.randomUUID(),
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
