package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.Side;
import org.example.common.model.cmd.TimeInForce;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.example.oms.service.command.CommandOrigin;
import org.example.oms.service.reconciliation.EventLogCoverageCheck;
import org.example.oms.service.reconciliation.EventLogReconciler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.MeterRegistry;
import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.resource.ClassLoaderResourceAccessor;

/**
 * SPEC-0147: every order that got an event since the last run is checked against its keys. The sample is
 * switched off here (0 recent, 0 random), so what is found is found by the set-based check. The schedule
 * is off, and each test starts with an empty history and a check that has not run yet.
 */
class EventLogCoverageIntegrationTest extends AbstractOrderTreeIntegrationTest {

    private static final String TAG_BEFORE = "before-033-order-event-keys-recorded-at";

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("coverage", "commands-coverage");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-coverage");
        registry.add("oms.reconciliation.recent", () -> "0");
        registry.add("oms.reconciliation.random", () -> "0");
    }

    @Autowired EventLogReconciler reconciler;
    @Autowired EventLogCoverageCheck coverage;
    @Autowired CommandDispatcher commandDispatcher;
    @Autowired JdbcTemplate jdbc;
    @Autowired MeterRegistry meterRegistry;

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(EventLogReconciler.class);

    @BeforeEach
    void emptyHistory() {
        for (String table : List.of("outbox", "order_execution_projection", "command_log", "executions", "order_events",
                "order_event_keys", "orders")) {
            jdbc.update("delete from " + table);
        }
        coverage.reset();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(logs);
    }

    /** AC-1. */
    @Test
    void consistentOrdersAreCoveredAndCounted() {
        orders(200, 3);
        double before = covered();

        EventLogReconciler.Result run = reconciler.reconcile();

        assertThat(run.covered()).isEqualTo(200);
        assertThat(covered() - before).isEqualTo(200.0);
        assertThat(run.inconsistent()).isEmpty();
        assertThat(run.gaps()).isEmpty();
        assertThat(gauge("oms.event_log.inconsistent")).isZero();
        assertThat(gauge("oms.event_log.gaps")).isZero();
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
                .contains("Event-log reconciliation: 200 orders covered, 0 sampled, 0 inconsistent, 0 with gaps");
    }

    /** AC-2. */
    @Test
    void aTxNrAheadOfTheEventsIsInconsistent() {
        orders(200, 3);
        jdbc.update("update orders set tx_nr = tx_nr + 1 where order_id = 'COV-77'");

        EventLogReconciler.Result run = reconciler.reconcile();

        assertThat(run.inconsistent()).containsExactly("COV-77");
        assertThat(run.gaps()).isEmpty();
        assertThat(gauge("oms.event_log.inconsistent")).isEqualTo(1.0);
        assertThat(warnings()).containsExactly("Event log inconsistent for order COV-77: txNr=4 highestVersion=3 keys=3");
    }

    /** AC-3. */
    @Test
    void aMissingVersionIsAGap() {
        orders(5, 4);
        jdbc.update("delete from order_event_keys where order_id = 'COV-2' and version = 3");
        jdbc.update("delete from order_event_keys where order_id = 'COV-4' and version = 1");

        EventLogReconciler.Result run = reconciler.reconcile();

        assertThat(run.gaps()).containsExactlyInAnyOrder("COV-2", "COV-4");
        assertThat(run.inconsistent()).isEmpty();
        assertThat(gauge("oms.event_log.gaps")).isEqualTo(2.0);
        assertThat(warnings()).containsExactlyInAnyOrder("Event log gap for order COV-2: txNr=4 highestVersion=4 keys=3",
                "Event log gap for order COV-4: txNr=4 highestVersion=4 keys=3");
    }

    /** An order can be both, and the log is bounded: 20 lines, then how many were left out. */
    @Test
    void theLogIsBounded() {
        orders(30, 3);
        jdbc.update("update orders set tx_nr = 9");
        jdbc.update("delete from order_event_keys where order_id = 'COV-1' and version = 2");

        EventLogReconciler.Result run = reconciler.reconcile();

        assertThat(run.inconsistent()).hasSize(30).doesNotHaveDuplicates();
        assertThat(run.gaps()).containsExactly("COV-1");
        assertThat(warnings()).hasSize(21).last().isEqualTo("Event-log reconciliation: 11 more findings not logged (31 in total)");
    }

    /** AC-8: retention removes an order from every table at once. */
    @Test
    void archivedOrdersAreNotReported() {
        orders(3, 3);
        for (String table : List.of("order_event_keys", "order_events", "orders")) {
            jdbc.update("delete from " + table + " where order_id = 'COV-2'");
        }

        EventLogReconciler.Result run = reconciler.reconcile();

        assertThat(run.covered()).isEqualTo(2);
        assertThat(run.inconsistent()).isEmpty();
        assertThat(run.gaps()).isEmpty();
    }

    /** Design D6. */
    @Test
    void keysWithoutAnOrderRowAreInconsistent() {
        orders(3, 3);
        jdbc.update("delete from orders where order_id = 'COV-2'");

        assertThat(reconciler.reconcile().inconsistent()).containsExactly("COV-2");
        assertThat(warnings()).containsExactly("Event log inconsistent for order COV-2: txNr=null highestVersion=3 keys=3");
    }

    /** No constraint keeps order_id unique in orders: a second row is a finding, and the run goes on. */
    @Test
    void anOrderWithTwoRowsIsInconsistent() {
        orders(3, 3);
        jdbc.update("insert into orders (id, order_id, tx_nr) values (nextval('order_seq'), 'COV-2', 3)");

        EventLogCoverageCheck.Coverage run = check(jdbc, Duration.ofMinutes(5)).run();

        assertThat(run.covered()).isEqualTo(3);
        assertThat(run.findings()).containsExactly(new EventLogCoverageCheck.Finding("COV-2", null, 3, 1, 3));
    }

    /** AC-4: a second run reads the overlap again, and nothing older. */
    @Test
    void anOrderNotChangedSinceTheLastRunIsNotRead() {
        orders(10, 2);
        assertThat(reconciler.reconcile().covered()).isEqualTo(10);

        assertThat(reconciler.reconcile().covered()).as("within the overlap").isEqualTo(10);

        recordedAgo(Duration.ofMinutes(5));
        assertThat(reconciler.reconcile().covered()).isZero();
    }

    /** AC-6. */
    @Test
    void theFirstRunLooksBack() {
        orders(2, 2);
        jdbc.update("update orders set tx_nr = 7 where order_id = 'COV-1'");
        recordedAgo(Duration.ofMinutes(10));
        assertThat(reconciler.reconcile().inconsistent()).containsExactly("COV-1");

        coverage.reset();
        recordedAgo(Duration.ofMinutes(61));
        assertThat(reconciler.reconcile().covered()).as("beyond the look-back of an hour").isZero();
    }

    /**
     * AC-9: 35 minutes in slices of 10 are four statements. A slice that fails ends the run; the next run
     * goes on where the last good slice ended, and still reports what the good slices had found.
     */
    @Test
    void aLongLookBackRunsInSlices() {
        orders(4, 2);
        for (int i = 1; i <= 4; i++) { // one order in each slice, oldest first
            jdbc.update("update order_event_keys set recorded_at = now() - make_interval(mins => ?) where order_id = ?", 40 - i * 10, "COV-" + i);
        }
        jdbc.update("update orders set tx_nr = 7 where order_id = 'COV-1'");
        RecordingJdbc recording = new RecordingJdbc(jdbc);
        EventLogCoverageCheck check = check(recording, Duration.ofMinutes(35));

        recording.failAt = 3;
        EventLogCoverageCheck.Coverage failed = check.run();
        assertThat(failed.failure()).isInstanceOf(QueryTimeoutException.class);
        assertThat(failed.findings()).extracting(EventLogCoverageCheck.Finding::orderId)
                .as("found before the failure").containsExactly("COV-1");
        assertThat(recording.checks()).hasSize(3);

        recording.failAt = 0;
        recording.statements.clear();
        EventLogCoverageCheck.Coverage resumed = check.run();
        assertThat(recording.checks()).as("the third and fourth slice, with the overlap").hasSize(2);
        assertThat(resumed.failure()).isNull();
        assertThat(resumed.findings()).as("reported once").isEmpty();

        recording.statements.clear();
        assertThat(check(recording, Duration.ofMinutes(35)).run().covered()).isEqualTo(4);
        assertThat(recording.checks()).hasSize(4);
    }

    /** AC-9: one statement, over keys and orders only. */
    @Test
    void twentyThousandOrdersInOneStatement() {
        jdbc.update("insert into orders (id, order_id, tx_nr) select nextval('order_seq'), 'COV-' || o, 4 from generate_series(1, 20000) o");
        jdbc.update("insert into order_event_keys (order_id, version) "
                + "select 'COV-' || o, v from generate_series(1, 20000) o, generate_series(1, 4) v");
        RecordingJdbc recording = new RecordingJdbc(jdbc);

        long start = System.nanoTime();
        EventLogCoverageCheck.Coverage run = check(recording, Duration.ofMinutes(5)).run();
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        System.out.printf("SPEC-0147: 20,000 orders with 80,000 keys checked in %d ms%n", took.toMillis());
        assertThat(run.covered()).isEqualTo(20_000);
        assertThat(run.findings()).isEmpty();
        assertThat(took).isLessThan(Duration.ofSeconds(5));
        assertThat(recording.checks()).hasSize(1);
        assertThat(recording.statements).noneMatch(sql -> sql.contains("order_events"));
    }

    /** AC-5: a command is in the check's snapshot wholly or not at all. */
    @Test
    void aCommandCommittingDuringTheCheckIsNotReported() throws Exception {
        int orders = 60;
        ExecutorService commands = Executors.newSingleThreadExecutor();
        int runs = 0;
        try {
            Future<?> applied = commands.submit(() -> {
                for (int i = 0; i < orders; i++) {
                    String orderId = createByCommand();
                    CommandDispatch accept = commandDispatcher.dispatch(new OrderAcceptCmd().type("OrderAcceptCmd")
                            .commandId(UUID.randomUUID().toString()).orderId(orderId), CommandOrigin.rest(null, Instant.now()));
                    assertThat(accept).isInstanceOf(CommandDispatch.Applied.class);
                }
            });
            while (!applied.isDone()) {
                assertClean(reconciler.reconcile());
                runs++;
            }
            applied.get();
        } finally {
            commands.shutdownNow();
        }

        EventLogReconciler.Result last = reconciler.reconcile();
        assertClean(last);
        assertThat(last.covered()).isEqualTo(orders);
        assertThat(runs).as("runs while commands were applied").isGreaterThan(5);
    }

    /** Changelog 033: keys from before it count as not changed; the trigger's new keys carry the time. */
    @Test
    void existingKeysHaveNoRecordedAtAndNewOnesDo() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("keys_recorded_at");
        liquibase("updateToTag", db, TAG_BEFORE, "primary");
        JdbcTemplate upgraded = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()));
        String event = "insert into order_events (id, order_id, version, event, resulting_state, time_stamp) "
                + "values (nextval('order_event_seq'), ?, 1, 'NEW_ORDER', 'UNACK', now())";
        upgraded.update(event, "OLD");

        liquibase("update", db, null, "primary");
        upgraded.update(event, "NEW");

        assertThat(upgraded.queryForList("select order_id from order_event_keys where recorded_at is null", String.class))
                .containsExactly("OLD");
        assertThat(upgraded.queryForObject("select count(*) from order_event_keys where order_id = 'NEW' "
                + "and recorded_at between now() - interval '1 minute' and now()", Integer.class)).isEqualTo(1);
        assertThat(new EventLogCoverageCheck(upgraded, Duration.ofHours(1), Duration.ofMinutes(2), Duration.ofMinutes(10)).run().covered())
                .isEqualTo(1);

        liquibase("rollback", db, TAG_BEFORE, "primary");
        upgraded.update(event, "AFTER-ROLLBACK");
        assertThat(upgraded.queryForObject("select count(*) from order_event_keys", Integer.class)).isEqualTo(3);
    }

    /** A default of its own would give the replica's copy of a key a time the primary's does not have. */
    @Test
    void theReplicaTakesTheTimeFromThePrimary() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("keys_recorded_at_replica");
        liquibase("update", db, null, "replica");
        JdbcTemplate replica = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()));

        assertThat(replica.queryForList("select column_default from information_schema.columns "
                + "where table_name = 'order_event_keys' and column_name = 'recorded_at'", String.class))
                .containsExactly((String) null);
    }

    // --- helpers -------------------------------------------------------------------------------

    /** Orders COV-1 to COV-n, each with events 1 to {@code versions}; the trigger writes the keys. */
    private void orders(int n, int versions) {
        jdbc.update("insert into orders (id, order_id, tx_nr) select nextval('order_seq'), 'COV-' || o, ? from generate_series(1, ?) o", versions, n);
        jdbc.update("insert into order_events (id, order_id, version, event, resulting_state, time_stamp) "
                + "select nextval('order_event_seq'), 'COV-' || o, v, 'NEW_ORDER', 'UNACK', now() "
                + "from generate_series(1, ?) o, generate_series(1, ?) v", n, versions);
    }

    private void recordedAgo(Duration ago) {
        jdbc.update("update order_event_keys set recorded_at = now() - make_interval(secs => ?)", ago.toSeconds());
    }

    private String createByCommand() {
        var order = new org.example.common.model.cmd.Order().clOrdId("CL-" + UUID.randomUUID()).sessionId("SES-COV")
                .account("ACC-SMOKE").symbol("AAPL").side(Side.BUY).ordType(OrdType.LIMIT).price(new BigDecimal("170"))
                .orderQty(new BigDecimal("10")).timeInForce(TimeInForce.DAY);
        CommandDispatch outcome = commandDispatcher.dispatch(
                new OrderCreateCmd().type("OrderCreateCmd").order(order), CommandOrigin.rest(null, Instant.now()));
        assertThat(outcome).isInstanceOf(CommandDispatch.Applied.class);
        return outcome.orderId();
    }

    private static void assertClean(EventLogReconciler.Result run) {
        assertThat(run.inconsistent()).isEmpty();
        assertThat(run.gaps()).isEmpty();
    }

    private static EventLogCoverageCheck check(JdbcTemplate jdbc, Duration lookback) {
        return new EventLogCoverageCheck(jdbc, lookback, Duration.ofMinutes(2), Duration.ofMinutes(10));
    }

    private List<String> warnings() {
        return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage).toList();
    }

    private double gauge(String name) {
        return meterRegistry.get(name).gauge().value();
    }

    private double covered() {
        return meterRegistry.get("oms.event_log.covered").counter().count();
    }

    /** Keeps the text of every query, and fails the n-th check when told to. */
    private static final class RecordingJdbc extends JdbcTemplate {
        private final List<String> statements = new ArrayList<>();
        private int failAt;

        RecordingJdbc(JdbcTemplate real) {
            super(real.getDataSource());
        }

        List<String> checks() {
            return statements.stream().filter(sql -> sql.contains("order_event_keys")).toList();
        }

        @Override
        public <T> T query(String sql, ResultSetExtractor<T> rse) {
            statements.add(sql);
            return super.query(sql, rse);
        }

        @Override
        public <T> T query(String sql, PreparedStatementSetter pss, ResultSetExtractor<T> rse) {
            statements.add(sql);
            if (failAt > 0 && checks().size() == failAt) {
                throw new QueryTimeoutException("cancelled by the test");
            }
            return super.query(sql, pss, rse);
        }
    }

    private static void liquibase(String command, MigrationDatabase db, String tag, String contexts) throws Exception {
        Scope.child(Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()), () -> {
            CommandScope scope = new CommandScope(command)
                    .addArgumentValue("changelogFile", "db/changelog/db.changelog-master.yaml")
                    .addArgumentValue("url", db.getJdbcUrl())
                    .addArgumentValue("username", db.getUsername())
                    .addArgumentValue("password", db.getPassword())
                    .addArgumentValue("contexts", contexts);
            if (tag != null) {
                scope.addArgumentValue("tag", tag);
            }
            scope.execute();
        });
    }
}
