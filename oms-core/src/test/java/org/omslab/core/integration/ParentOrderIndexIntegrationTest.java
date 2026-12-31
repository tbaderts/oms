package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.omslab.common.model.CancelState;
import org.omslab.core.config.ParentOrderIndexChangelogTest;
import org.omslab.core.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
 * SPEC-0189: the market orders of a client order are found through the partial index
 * {@code idx_orders_parent_order_id}, and changelog 037 builds it on a database in use.
 */
class ParentOrderIndexIntegrationTest extends AbstractSqlCountingIntegrationTest {

    private static final String INDEX = "idx_orders_parent_order_id";
    private static final String TAG_BEFORE = "before-037-orders-parent-order-id-index";
    private static final String PARENT = "PIX-500";
    private static final Pattern BY_PARENT = Pattern.compile("parent_order_id\\s*=\\s*\\?");
    /** One client order with nine market orders in every ten rows. */
    private static final String INSERT_TREES = "insert into orders "
            + "(id, order_id, parent_order_id, root_order_id, leg, account, state, cancel_state, order_qty, leaves_qty, pending_order_qty) "
            + "select -n, case when n % 10 = 0 then 'PIX-' || (n / 10) else 'PIX-' || (n / 10) || '-' || (n % 10) end, "
            + "case when n % 10 > 0 then 'PIX-' || (n / 10) end, 'PIX-' || (n / 10), case when n % 10 = 0 then 'CLI' else 'MKT' end, "
            + "'PIX-ACC-' || (n % 50), (array['NEW','UNACK','LIVE','FILLED','CXL','REJ','CLOSED','EXP'])[n % 8 + 1], "
            + "case when n % 7 = 0 then 'PMOD' end, 100, n % 3 * 50, case when n % 7 = 0 then 150 end "
            + "from generate_series(0, ? - 1) n";

    @Autowired JdbcTemplate jdbc;
    @Autowired OrderRepository orders;

    /** AC-1. */
    @Test
    void migratedDatabaseHasTheIndex() {
        assertThat(validIndexes(jdbc)).singleElement().asString()
                .endsWith("ON public.orders USING btree (parent_order_id) WHERE (parent_order_id IS NOT NULL)");
    }

    /** AC-2 and AC-5. */
    @Test
    void existingOrdersKeepTheirValuesAndRollbackDropsTheIndex() throws Exception {
        MigrationDatabase db = databaseBefore037();
        JdbcTemplate database = jdbc(db);
        assertThat(database.update(INSERT_TREES, 1_000)).isEqualTo(1_000);
        List<String> before = rows(database);

        liquibase("updateToTag", db.getJdbcUrl(), MigrationDatabase.BEFORE_ORDER_VERSION_NAMES);
        assertThat(validIndexes(database)).hasSize(1);
        assertThat(rows(database)).isEqualTo(before);

        liquibase("rollback", db.getJdbcUrl(), TAG_BEFORE);
        assertThat(indexCount(database)).isZero();
        assertThat(rows(database)).isEqualTo(before);
    }

    /** Design D3: a build that failed leaves an invalid index of the same name, and the next start repairs it. */
    @Test
    void anInvalidIndexIsBuiltAgain() throws Exception {
        MigrationDatabase db = databaseBefore037();
        JdbcTemplate database = jdbc(db);
        database.execute("create index " + INDEX + " on orders (parent_order_id) where parent_order_id is not null");
        database.update("update pg_index set indisvalid = false where indexrelid = ?::regclass", INDEX);
        assertThat(validIndexes(database)).isEmpty();

        liquibase("updateToTag", db.getJdbcUrl(), MigrationDatabase.BEFORE_ORDER_VERSION_NAMES);

        assertThat(validIndexes(database)).hasSize(1);
    }

    /**
     * Design D2: the build waits for a transaction that is open on orders for longer than the migration's
     * lock limit, here 500 ms, and other writes to orders go on meanwhile.
     */
    @Test
    void theBuildOutwaitsAnOpenTransactionWithoutBlockingWrites() throws Exception {
        MigrationDatabase db = databaseBefore037();
        JdbcTemplate database = jdbc(db);
        String url = db.getJdbcUrl() + (db.getJdbcUrl().contains("?") ? "&" : "?") + "options=-c%20lock_timeout=500";

        CompletableFuture<Void> migration;
        try (Connection open = database.getDataSource().getConnection()) {
            open.setAutoCommit(false);
            open.createStatement().executeUpdate("insert into orders (id, order_id) values (-1, 'PIX-OPEN')");
            migration = CompletableFuture.runAsync(() -> {
                try {
                    liquibase("updateToTag", url, MigrationDatabase.BEFORE_ORDER_VERSION_NAMES);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            await().atMost(Duration.ofSeconds(60)).until(() -> migration.isDone() || database.queryForObject(
                    "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock' "
                            + "and query like 'CREATE INDEX CONCURRENTLY%' and query_start < clock_timestamp() - interval '1500 ms'",
                    Integer.class) == 1);
            assertThat(migration).as("the build is still waiting").isNotDone();
            database.execute("set lock_timeout = '1s'; insert into orders (id, order_id, parent_order_id) values (-2, 'PIX-2', 'PIX-OPEN')");
            open.commit();
        }

        migration.get(60, TimeUnit.SECONDS);
        assertThat(validIndexes(database)).hasSize(1);
    }

    /** Design D2: the changeset only raises the lock limit. The replica has none, and must not get one. */
    @ParameterizedTest
    @CsvSource({"3s, 2min", "0, 0", "5min, 5min"})
    void theLockLimitIsOnlyRaised(String session, String duringTheBuild) throws Exception {
        try (Connection connection = jdbc.getDataSource().getConnection(); Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("set local lock_timeout = '" + session + "'");
            statement.execute(ParentOrderIndexChangelogTest.raiseLockLimit());
            try (ResultSet limit = statement.executeQuery("show lock_timeout")) {
                assertThat(limit.next()).isTrue();
                assertThat(limit.getString(1)).isEqualTo(duringTheBuild);
            } finally {
                connection.rollback();
            }
        }
    }

    /** AC-3: the statements Hibernate sends, explained with the planner's default settings. */
    @Test
    void everyQueryByParentUsesTheIndex() {
        Map<String, Runnable> queries = new LinkedHashMap<>();
        queries.put("findByParentOrderId", () -> orders.findByParentOrderId(PARENT));
        queries.put("countByParentOrderId", () -> orders.countByParentOrderId(PARENT));
        queries.put("existsOpenChild", () -> orders.existsOpenChild(PARENT));
        queries.put("findOpenChildren", () -> orders.findOpenChildren(PARENT));
        queries.put("findPendingChildIds", () -> orders.findPendingChildIds(PARENT));
        queries.put("existsPendingChild", () -> orders.existsPendingChild(PARENT, CancelState.PMOD));
        queries.put("sumPendingIncreases", () -> orders.sumPendingIncreases(PARENT));
        // The one other query that names the field looks up the parent itself, by its order id.
        List<String> expected = new ArrayList<>(queries.keySet());
        expected.add("sumOpenExposure");
        assertThat(Arrays.stream(OrderRepository.class.getDeclaredMethods()).filter(ParentOrderIndexIntegrationTest::namesTheParent)
                .map(Method::getName)).as("queries that name parentOrderId").containsExactlyInAnyOrderElementsOf(expected);

        Map<String, String> statements = new LinkedHashMap<>();
        queries.forEach((name, query) -> {
            SqlCounter.reset();
            query.run();
            assertThat(SqlCounter.recorded().stream().filter(sql -> BY_PARENT.matcher(sql).find())).as(name).singleElement()
                    .satisfies(sql -> statements.put(name, sql));
        });

        Map<String, JsonNode> plans = plansOver100_000Orders(statements);
        assertThat(plans).hasSize(queries.size()).allSatisfy((name, plan) -> {
            assertThat(nodes(plan)).extracting(node -> node.path("Node Type").asString()).as(name).doesNotContain("Seq Scan");
            assertThat(nodes(plan).stream().filter(node -> node.has("Index Name"))).as(name).singleElement().satisfies(scan -> {
                assertThat(scan.path("Index Name").asString()).isEqualTo(INDEX);
                assertThat(scan.path("Index Cond").asString()).contains("parent_order_id");
            });
        });
    }

    private static boolean namesTheParent(Method method) {
        Query query = method.getAnnotation(Query.class);
        return query == null ? method.getName().contains("ParentOrderId") : query.value().contains("parentOrderId");
    }

    /** The transaction, and the orders with it, is rolled back. */
    private Map<String, JsonNode> plansOver100_000Orders(Map<String, String> statements) {
        return new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())).execute(status -> {
            status.setRollbackOnly();
            assertThat(jdbc.update(INSERT_TREES, 100_000)).isEqualTo(100_000);
            jdbc.execute("analyze orders");
            Map<String, JsonNode> plans = new LinkedHashMap<>();
            statements.forEach((name, sql) -> {
                Object[] arguments = name.equals("existsPendingChild")
                        ? new Object[] {PARENT, CancelState.PMOD.name()} : new Object[] {PARENT};
                String json = jdbc.queryForObject("explain (format json) " + sql, String.class, arguments);
                plans.put(name, JsonMapper.shared().readTree(json).get(0).get("Plan"));
            });
            return plans;
        });
    }

    private static List<JsonNode> nodes(JsonNode plan) {
        List<JsonNode> all = new ArrayList<>(List.of(plan));
        plan.path("Plans").forEach(child -> all.addAll(nodes(child)));
        return all;
    }

    /** The definitions of the valid indexes on parent_order_id. */
    private static List<String> validIndexes(JdbcTemplate database) {
        return database.queryForList("select pg_get_indexdef(i.indexrelid) from pg_index i "
                + "join pg_attribute a on a.attrelid = i.indrelid and a.attnum = any (i.indkey) "
                + "where i.indrelid = 'orders'::regclass and a.attname = 'parent_order_id' and i.indisvalid", String.class);
    }

    private static int indexCount(JdbcTemplate database) {
        return database.queryForObject("select count(*) from pg_indexes where indexname = ?", Integer.class, INDEX);
    }

    private static List<String> rows(JdbcTemplate database) {
        return database.queryForList("select to_jsonb(o)::text from orders o order by id", String.class);
    }

    /** One database for the three migration tests, each of which finds it without orders, index and changelog 037. */
    private static MigrationDatabase databaseBefore037() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("parent_order_index");
        liquibase("updateToTag", db.getJdbcUrl(), TAG_BEFORE);
        JdbcTemplate database = jdbc(db);
        if (indexCount(database) > 0) {
            liquibase("rollback", db.getJdbcUrl(), TAG_BEFORE);
        }
        database.update("delete from orders");
        assertThat(indexCount(database)).isZero();
        return db;
    }

    private static JdbcTemplate jdbc(MigrationDatabase db) {
        return new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()));
    }

    private static void liquibase(String command, String url, String tag) throws Exception {
        Scope.child(Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()), () -> {
            CommandScope scope = new CommandScope(command)
                    .addArgumentValue("changelogFile", "db/changelog/db.changelog-master.yaml")
                    .addArgumentValue("url", url)
                    .addArgumentValue("username", AbstractKafkaPostgresIntegrationTest.postgres.getUsername())
                    .addArgumentValue("password", AbstractKafkaPostgresIntegrationTest.postgres.getPassword());
            if (tag != null) {
                scope.addArgumentValue("tag", tag);
            }
            scope.execute();
        });
    }
}
