package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.resource.ClassLoaderResourceAccessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0142 AC-1 and AC-2: events are found by order id and version through
 * {@code idx_order_events_order_id_version} in every monthly partition, and an order's events come
 * out of it in version order.
 *
 * <p>The planner prefers a sequential scan on small tables, so the plans are read with those turned
 * off: what is asserted is what the index can serve, not a cost estimate.
 */
class OrderEventIndexIntegrationTest extends AbstractSqlCountingIntegrationTest {

    private static final String INDEX = "idx_order_events_order_id_version";
    private static final String ORDER = "IDX-1";
    private static final String TAG_BEFORE = "before-030-order-events-order-id-version-index";
    private static final int EVENTS = 100_000;

    @Autowired JdbcTemplate jdbc;

    /** Two events of one order, a month apart, so they are in two partitions. */
    @BeforeEach
    void eventsInTwoPartitions() {
        jdbc.update("delete from order_events where order_id like 'IDX-%'");
        jdbc.update("delete from order_event_keys where order_id like 'IDX-%'");
        insert(1, "now()");
        insert(2, "now() + interval '1 month'");
        assertThat(jdbc.queryForList("select distinct tableoid::regclass::text from order_events where order_id = ?", String.class, ORDER))
                .as("partitions with events of the order").hasSize(2);
    }

    /** AC-1. */
    @Test
    void lookupByOrderIdAndVersionUsesTheIndexInEveryPartition() {
        List<JsonNode> scans = scans(explain("select * from order_events where order_id = '" + ORDER + "' and version = 2"));

        assertThat(scans).hasSize(partitions().size());
        assertThat(scans).allSatisfy(scan -> {
            assertThat(indexParent(scan.path("Index Name").asString())).isEqualTo(INDEX);
            assertThat(scan.path("Index Cond").asString()).contains("order_id").contains("version");
        });
        assertThat(jdbc.queryForObject("select count(*) from pg_indexes where indexname = 'idx_order_events_order_id'", Integer.class))
                .as("the index it replaces is gone").isZero();
    }

    /** AC-2. */
    @Test
    void readingAnOrdersEventsInVersionOrderNeedsNoSort() {
        JsonNode plan = explain("select * from order_events where order_id = '" + ORDER + "' order by version");

        assertThat(nodes(plan)).extracting(node -> node.path("Node Type").asString()).doesNotContain("Sort", "Incremental Sort", "Seq Scan");
        assertThat(scans(plan)).hasSize(partitions().size())
                .allSatisfy(scan -> assertThat(indexParent(scan.path("Index Name").asString())).isEqualTo(INDEX));
    }

    /**
     * The relay's own queries (their text as the repositories declare it) look each key up in the
     * index of every partition, and in the unique index of the executions.
     */
    @Test
    void theRelaysBatchQueriesLookEachKeyUpByIndex() throws Exception {
        String events = OrderEventRepository.class.getMethod("findSnapshots", String[].class, Long[].class)
                .getAnnotation(Query.class).value()
                .replace(":orderIds", "'{IDX-1,IDX-1}'").replace(":versions", "'{1,2}'");
        List<JsonNode> eventScans = scans(explain(events)).stream()
                .filter(scan -> scan.path("Relation Name").asString().startsWith("order_events")).toList();
        assertThat(eventScans).hasSize(partitions().size()).allSatisfy(scan -> {
            assertThat(indexParent(scan.path("Index Name").asString())).isEqualTo(INDEX);
            assertThat(scan.path("Index Cond").asString()).contains("order_id").contains("version");
        });

        String executions = ExecutionRepository.class.getMethod("findByOrderIdsAndExecIds", String[].class, String[].class)
                .getAnnotation(Query.class).value()
                .replace(":orderIds", "'{IDX-1,IDX-1}'").replace(":execIds", "'{E1,E2}'");
        assertThat(scans(explain(executions)).stream().filter(scan -> scan.path("Relation Name").asString().equals("executions")))
                .singleElement().satisfies(scan -> {
                    assertThat(scan.path("Index Name").asString()).isEqualTo("uq_executions_order_id_execid");
                    assertThat(scan.path("Index Cond").asString()).contains("order_id").contains("execid");
                });
    }

    /**
     * Changelog 030 on a database that already holds 100,000 events in two partitions: it replaces the
     * index, and its rollback puts the old one back. The time of the build, for which writes to
     * order_events wait, is logged.
     */
    @Test
    void theIndexIsBuiltOverExistingEvents() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("order_events_index");
        liquibase("updateToTag", db, TAG_BEFORE);
        JdbcTemplate old = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()));
        assertThat(eventIndexes(old)).contains("idx_order_events_order_id").doesNotContain(INDEX);
        old.update("insert into order_events (id, order_id, version, event, resulting_state, time_stamp) "
                + "select n, 'IDX-' || (n / 10), n % 10 + 1, 'NEW_ORDER', 'UNACK', now() + (n % 2) * interval '1 month' "
                + "from generate_series(1, " + EVENTS + ") n");

        long start = System.nanoTime();
        liquibase("updateToTag", db, MigrationDatabase.BEFORE_ORDER_VERSION_NAMES);
        System.out.printf("SPEC-0142 changelog 030 over %d events: %d ms, Liquibase's own start included%n",
                EVENTS, (System.nanoTime() - start) / 1_000_000);
        assertThat(eventIndexes(old)).contains(INDEX).doesNotContain("idx_order_events_order_id");

        liquibase("rollback", db, TAG_BEFORE);
        assertThat(eventIndexes(old)).contains("idx_order_events_order_id").doesNotContain(INDEX);
        assertThat(old.queryForObject("select count(*) from order_events", Integer.class)).isEqualTo(EVENTS);
    }

    private static List<String> eventIndexes(JdbcTemplate database) {
        return database.queryForList("select indexname from pg_indexes where tablename = 'order_events'", String.class);
    }

    private static void liquibase(String command, MigrationDatabase db, String tag) throws Exception {
        Scope.child(Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()), () -> {
            CommandScope scope = new CommandScope(command)
                    .addArgumentValue("changelogFile", "db/changelog/db.changelog-master.yaml")
                    .addArgumentValue("url", db.getJdbcUrl())
                    .addArgumentValue("username", db.getUsername())
                    .addArgumentValue("password", db.getPassword());
            if (tag != null) {
                scope.addArgumentValue("tag", tag);
            }
            scope.execute();
        });
    }

    private void insert(int version, String timeStamp) {
        jdbc.update("insert into order_events (id, order_id, version, event, resulting_state, time_stamp) "
                + "values (nextval('order_event_seq'), ?, ?, 'NEW_ORDER', 'UNACK', " + timeStamp + ")", ORDER, version);
    }

    private List<String> partitions() {
        return jdbc.queryForList("select inhrelid::regclass::text from pg_inherits where inhparent = 'order_events'::regclass", String.class);
    }

    /** The parent index of a partition's index; empty when it has none. */
    private String indexParent(String partitionIndex) {
        return jdbc.queryForList("select inhparent::regclass::text from pg_inherits where inhrelid = ?::regclass", String.class, partitionIndex)
                .stream().findFirst().orElse("");
    }

    /**
     * 100 orders of 10 events in every partition and of 10 executions, with statistics. On the few rows the other tests leave,
     * every index that starts with order_id costs the planner the same and it may pick any of them.
     */
    private void seedAndAnalyze() {
        List<String> partitions = partitions();
        for (int i = 0; i < partitions.size(); i++) {
            String from = jdbc.queryForObject("select substring(pg_get_expr(relpartbound, oid) from 'FROM \\(''([^'']+)''\\)') "
                    + "from pg_class where oid = ?::regclass", String.class, partitions.get(i));
            String timeStamp = from == null ? "now() + interval '100 years'" : "timestamptz '" + from + "' + interval '1 day'";
            jdbc.update("insert into order_events (id, order_id, version, event, resulting_state, time_stamp) "
                    + "select nextval('order_event_seq'), 'IDX-' || o, " + (i * 10 + 2) + " + v, 'NEW_ORDER', 'UNACK', " + timeStamp
                    + " from generate_series(1, 100) o, generate_series(1, 10) v");
        }
        assertThat(jdbc.queryForObject("select count(distinct tableoid) from order_events where order_id = ?", Integer.class, ORDER))
                .as("partitions with events of the order").isEqualTo(partitions.size());
        jdbc.execute("analyze order_events");
        jdbc.update("insert into executions (id, order_id, execid) "
                + "select -(o * 10 + v), 'IDX-' || o, 'E' || v from generate_series(1, 100) o, generate_series(1, 10) v");
        jdbc.execute("analyze executions");
    }

    /** The plan over the seeded rows; the transaction, and the rows with it, is rolled back. */
    private JsonNode explain(String query) {
        String json = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())).execute(status -> {
            seedAndAnalyze();
            status.setRollbackOnly();
            for (String off : List.of("enable_seqscan", "enable_sort", "enable_bitmapscan")) {
                jdbc.execute("set local " + off + " = off");
            }
            return jdbc.queryForObject("explain (format json) " + query, String.class);
        });
        return JsonMapper.shared().readTree(json).get(0).get("Plan");
    }

    private static List<JsonNode> scans(JsonNode plan) {
        return nodes(plan).stream().filter(node -> node.path("Node Type").asString().contains("Scan")).toList();
    }

    private static List<JsonNode> nodes(JsonNode plan) {
        List<JsonNode> all = new ArrayList<>(List.of(plan));
        plan.path("Plans").forEach(child -> all.addAll(nodes(child)));
        return all;
    }
}
