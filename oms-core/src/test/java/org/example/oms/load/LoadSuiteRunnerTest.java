package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The load suite (SPEC-0024): a scripted order flow against a running stack, measured.
 *
 * <p>Runs only with {@code OMS_LOAD_SUITE=true}, against oms-core with Kafka on and the exchange
 * simulator connected (the root docker compose). It submits MARKET orders through the command API,
 * waits for every one to reach a terminal state, and writes a report of throughput and the SLA
 * timers' percentiles over this run. See oms-knowledge-base/architecture/context/exchange-simulator.md §8.
 *
 * <p>It also reads PostgreSQL's WAL position before and after the run, through
 * {@code OMS_LOAD_DB_URL}, {@code OMS_LOAD_DB_USER} and {@code OMS_LOAD_DB_PASSWORD} (the compose
 * database by default), and reports the WAL bytes written as the run's write volume (SPEC-0047).
 */
@EnabledIfEnvironmentVariable(named = "OMS_LOAD_SUITE", matches = "true")
class LoadSuiteRunnerTest {

    /** The order SLA timers, as Prometheus names their histograms. */
    static final List<String> SLA_TIMERS = List.of(
            "oms_order_time_to_ack",
            "oms_order_oms_processing_time",
            "oms_order_market_round_trip",
            "oms_order_time_to_market");

    private static final Set<String> TERMINAL = Set.of("FILLED", "CXL", "REJ", "CLOSED");
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String baseUrl = env("OMS_LOAD_BASE_URL", "http://localhost:8090");
    private final int orders = Integer.parseInt(env("OMS_LOAD_ORDERS", "500"));
    private final int concurrency = Integer.parseInt(env("OMS_LOAD_CONCURRENCY", "8"));
    private final int fillSlices = Integer.parseInt(env("OMS_LOAD_FILL_SLICES", "1"));
    private final Duration timeout = Duration.ofSeconds(Long.parseLong(env("OMS_LOAD_TIMEOUT_SECONDS", "600")));
    private final Path reportDir = Path.of(env("OMS_LOAD_REPORT_DIR", "build/load-reports"));
    private final String dbUrl = env("OMS_LOAD_DB_URL", "jdbc:postgresql://localhost:5432/postgres");
    private final String dbUser = env("OMS_LOAD_DB_USER", "postgres");
    private final String dbPassword = env("OMS_LOAD_DB_PASSWORD", "changeme");
    // oms-core's API needs a bearer token (SPEC-0097): oms-client to create and read.
    private final DevTokenClient tokens = new DevTokenClient(http,
            env("OMS_LOAD_TOKEN_URI", "http://localhost:8180/realms/oms/protocol/openid-connect/token"),
            env("OMS_LOAD_CLIENT_ID", "oms-dev-tools"),
            env("OMS_LOAD_CLIENT_SECRET", "dev-tools-secret"));
    // OrderCloseCmd and /actuator/prometheus need oms-ops (SPEC-0098).
    private final DevTokenClient opsTokens = DevTokenClient.ops(http,
            env("OMS_LOAD_TOKEN_URI", "http://localhost:8180/realms/oms/protocol/openid-connect/token"),
            env("OMS_LOAD_OPS_CLIENT_ID", "oms-ops-dev"),
            env("OMS_LOAD_OPS_CLIENT_SECRET", "dev-ops-secret"),
            System.getenv("OMS_LOAD_OPS_TOKEN"));

    @Test
    void runsScriptedFlowAndWritesReport() throws Exception {
        String run = UUID.randomUUID().toString().substring(0, 8);
        PrometheusSnapshot before = scrape();
        String walBefore = walPosition();
        Long historyBytesBefore = historyBytes();

        Instant startedAt = Instant.now();
        long start = System.nanoTime();
        List<String> orderIds = submitOrders(run);
        Map<String, Long> finalStates = awaitTerminal(orderIds);
        Duration duration = Duration.ofNanos(System.nanoTime() - start);

        PrometheusSnapshot after = scrape();
        Long walBytes = walBytesSince(walBefore);
        Map<String, String> applied = Map.of("outcome", "applied");
        long consumed = Math.round(after.sum("oms_commands_consumed_total", applied)
                - before.sum("oms_commands_consumed_total", applied));

        Map<String, LoadReport.Percentiles> latencies = new LinkedHashMap<>();
        for (String timer : SLA_TIMERS) {
            String histogram = timer + "_seconds";
            latencies.put(timer, new LoadReport.Percentiles(
                    PrometheusSnapshot.countBetween(before, after, histogram),
                    millis(PrometheusSnapshot.quantileBetween(before, after, histogram, 0.50)),
                    millis(PrometheusSnapshot.quantileBetween(before, after, histogram, 0.95)),
                    millis(PrometheusSnapshot.quantileBetween(before, after, histogram, 0.99))));
        }

        LoadReport report = new LoadReport(startedAt, baseUrl, orders, concurrency, fillSlices, duration,
                orderIds.size() + consumed, walBytes, latencies, finalStates);
        Path file = LoadReportWriter.write(report, reportDir);
        System.out.println("Load report written to " + file.toAbsolutePath());
        System.out.println(LoadReportWriter.render(report));
        measureRetention(orderIds, historyBytesBefore, walBefore);

        assertEquals(orders, orderIds.size(), "every create was applied");
        assertTrue(Files.exists(file));
        // The report states fillSlices from OMS_LOAD_FILL_SLICES; the simulator's own setting decides
        // what happened. Each filled order costs one accept plus one command per slice from Kafka, so a
        // mismatch (or other traffic on the stack) shows here and the report is not a valid baseline.
        long filled = finalStates.getOrDefault("FILLED", 0L);
        assertEquals(filled * (1 + fillSlices), consumed,
                "Kafka commands applied do not match " + filled + " filled orders x (1 accept + " + fillSlices
                        + " fill slices): set OMS_LOAD_FILL_SLICES to the simulator's SIMULATOR_FILL_SLICES,"
                        + " and run on an otherwise idle stack");
    }

    private List<String> submitOrders(String run) throws Exception {
        List<String> orderIds = Collections.synchronizedList(new ArrayList<>());
        try (ExecutorService pool = Executors.newFixedThreadPool(concurrency)) {
            List<Future<?>> submitted = new ArrayList<>();
            for (int i = 0; i < orders; i++) {
                String clOrdId = "LOAD-" + run + "-" + i;
                submitted.add(pool.submit(() -> {
                    orderIds.add(create(clOrdId));
                    return null;
                }));
            }
            for (Future<?> future : submitted) {
                future.get();
            }
        }
        return orderIds;
    }

    private String create(String clOrdId) throws IOException, InterruptedException {
        String body = """
                {"type":"OrderCreateCmd","version":"1.0.0","order":{
                  "sessionId":"load-suite","clOrdId":"%s","account":"load-account","handlInst":"AUTO",
                  "securityIdSource":"ISIN","securityId":"US0378331005","symbol":"AAPL","side":"BUY",
                  "ordType":"MARKET","priceType":"PER_UNIT","orderQty":100,"timeInForce":"DAY",
                  "exDestination":"XSIM","settlCurrency":"USD"}}""".formatted(clOrdId);
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/command/execute"))
                        .header("Content-Type", "application/json")
                        .header("Authorization", tokens.authorization())
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
            throw new IllegalStateException("Create " + clOrdId + " answered " + response.statusCode() + ": " + response.body());
        }
        return JSON.readTree(response.body()).get("id").asString();
    }

    /** Polls until every order is terminal; returns how many ended in each state. */
    private Map<String, Long> awaitTerminal(List<String> orderIds) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        Map<String, String> states = new LinkedHashMap<>();
        List<String> open = new ArrayList<>(orderIds);
        while (!open.isEmpty()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError(open.size() + " order(s) not terminal after " + timeout + ", e.g. " + open.getFirst());
            }
            List<String> stillOpen = new ArrayList<>();
            for (String orderId : open) {
                String state = stateOf(orderId);
                if (state != null && TERMINAL.contains(state)) {
                    states.put(orderId, state);
                } else {
                    stillOpen.add(orderId);
                }
            }
            open = stillOpen;
            if (!open.isEmpty()) {
                Thread.sleep(200);
            }
        }
        Map<String, Long> counts = new TreeMap<>();
        states.values().forEach(state -> counts.merge(state, 1L, Long::sum));
        return counts;
    }

    private String stateOf(String orderId) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/query/orders/" + orderId))
                        .header("Authorization", tokens.authorization()).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            return null;
        }
        JsonNode state = JSON.readTree(response.body()).get("state");
        return state == null || state.isNull() ? null : state.asString();
    }

    /**
     * SPEC-0052 AC-10: storage per order and, with {@code OMS_LOAD_RETENTION_PASS=true}, the vacuum cost
     * of archiving, projected over a year against the proposed budgets. Written next to the load report
     * as {@code retention-<timestamp>.txt}.
     *
     * <p>The run's orders are closed first, as every retained order is at steady state. Without the
     * retention pass, storage and WAL are then measured (oms-core on its default retention, so nothing
     * is archived meanwhile). The retention pass instead waits for oms-core to archive them and times
     * the vacuum, so run oms-core with the replica on, {@code OMS_RETENTION_CLOSED_ORDER_DAYS=0} and a
     * short {@code OMS_RETENTION_INTERVAL_MS}, on an otherwise idle stack; storage is not measured then.
     *
     * <p>Storage is the history tables' growth over the run. Measure it over many orders
     * ({@code OMS_LOAD_ORDERS=5000}): on a few hundred, page and index splits dominate, and growth
     * after a {@code VACUUM FULL} (indexes packed tight) overstates it. The report adds the whole
     * history's bytes per order held, as a cross-check.
     */
    private void measureRetention(List<String> orderIds, Long historyBytesBefore, String walBefore) throws Exception {
        if (historyBytesBefore == null || orderIds.isEmpty()) {
            System.out.println("No retention figures: history table sizes could not be read");
            return;
        }
        // Every retained order is CLOSED at steady state: close the run's orders before measuring, so
        // storage and WAL include the CLOSE event, its key, its command-log row and the order update.
        for (String orderId : orderIds) {
            close(orderId);
        }
        awaitClosed(orderIds);
        boolean retentionPass = "true".equalsIgnoreCase(env("OMS_LOAD_RETENTION_PASS", "false"));
        Long bytesPerOrder = null;
        Long walPerOrder = null;
        String storageLines = "";
        if (!retentionPass) {
            Long historyBytesAfter = historyBytes();
            Long walBytes = walBytesSince(walBefore);
            if (historyBytesAfter == null) {
                System.out.println("No retention figures: history table sizes could not be read");
                return;
            }
            bytesPerOrder = (historyBytesAfter - historyBytesBefore) / orderIds.size();
            walPerOrder = walBytes == null ? null : walBytes / orderIds.size();
            Map<String, Long> held = ordersHeldByState();
            long ordersHeld = held.values().stream().mapToLong(Long::longValue).sum();
            storageLines = String.format(java.util.Locale.ROOT, "%n  measured on %d orders, created to CLOSED: history tables grew %,d bytes",
                            orderIds.size(), historyBytesAfter - historyBytesBefore)
                    // cross-check: the whole history's bytes per order held. It is a per-CLOSED-order
                    // figure only when every order held is CLOSED (a clean history), hence the states.
                    + (ordersHeld > 0
                            ? String.format(java.util.Locale.ROOT, "%n  density: %,d bytes for %,d orders held %s = %,d bytes per order%s",
                                    historyBytesAfter, ordersHeld, held, historyBytesAfter / ordersHeld,
                                    held.keySet().equals(java.util.Set.of("CLOSED")) ? "" : " (mixed states: not a per-CLOSED-order figure)")
                            : "")
                    + replicaLine();
        }
        double vacuumMillisPerOrder = Double.NaN;
        if (retentionPass) {
            // oms-core (retention 0) archives the orders as soon as they close, so storage is not
            // measured in this mode: measure it in a run without the retention pass.
            awaitArchived(orderIds);
            long start = System.nanoTime();
            try (Connection db = DriverManager.getConnection(dbUrl, dbUser, dbPassword);
                    Statement statement = db.createStatement()) {
                for (String table : HISTORY_TABLES) {
                    statement.execute("VACUUM " + table);
                }
            }
            vacuumMillisPerOrder = (System.nanoTime() - start) / 1e6 / orderIds.size();
        }
        // null storage or NaN vacuum: not measured, no verdict. Negative growth fails the run.
        RetentionProjection projection = RetentionProjection.proposed(bytesPerOrder, walPerOrder, vacuumMillisPerOrder);
        String text = projection.report() + storageLines
                + (retentionPass ? String.format(java.util.Locale.ROOT, "%n  retention pass: %d orders closed and archived", orderIds.size()) : "");
        Files.createDirectories(reportDir);
        Path file = reportDir.resolve("retention-" + Instant.now().toString().replace(':', '-') + ".txt");
        Files.writeString(file, text);
        System.out.println(text);
        System.out.println("Retention projection written to " + file.toAbsolutePath());
    }

    /** The order-history tables: those archiving deletes from. */
    private static final List<String> HISTORY_TABLES =
            List.of("orders", "order_events", "order_event_keys", "executions", "command_log", "order_execution_projection");

    /** The orders the OMS database holds, by state. */
    private Map<String, Long> ordersHeldByState() throws SQLException {
        Map<String, Long> byState = new java.util.TreeMap<>();
        try (Connection db = DriverManager.getConnection(dbUrl, dbUser, dbPassword);
                Statement statement = db.createStatement();
                ResultSet rows = statement.executeQuery("select state, count(*) from orders group by state")) {
            while (rows.next()) {
                byState.put(rows.getString(1), rows.getLong(2));
            }
        }
        return byState;
    }

    /** The archive replica's history size and orders, for the record (SPEC-0052); empty if unreachable. */
    private String replicaLine() {
        String url = env("OMS_LOAD_REPLICA_DB_URL", "jdbc:postgresql://localhost:5433/oms_replica");
        Long bytes = historyBytes(url, env("OMS_LOAD_REPLICA_DB_USER", "postgres"), env("OMS_LOAD_REPLICA_DB_PASSWORD", "changeme"));
        if (bytes == null) {
            return "";
        }
        try (Connection db = DriverManager.getConnection(url, env("OMS_LOAD_REPLICA_DB_USER", "postgres"),
                        env("OMS_LOAD_REPLICA_DB_PASSWORD", "changeme"));
                Statement statement = db.createStatement();
                ResultSet row = statement.executeQuery("select count(*) from orders")) {
            row.next();
            return String.format(java.util.Locale.ROOT, "%n  replica: %,d bytes of history for %,d orders (no deletes: it only grows)",
                    bytes, row.getLong(1));
        } catch (SQLException e) {
            return "";
        }
    }

    /** Table and index bytes of the order-history tables, order_events' partitions included; null if unreadable. */
    private Long historyBytes() {
        return historyBytes(dbUrl, dbUser, dbPassword);
    }

    private Long historyBytes(String dbUrl, String dbUser, String dbPassword) {
        try (Connection db = DriverManager.getConnection(dbUrl, dbUser, dbPassword);
                Statement statement = db.createStatement();
                ResultSet row = statement.executeQuery(
                        "select coalesce(sum(pg_total_relation_size(c.oid)), 0) from pg_class c"
                                + " where c.relname in ('orders', 'order_event_keys', 'executions', 'command_log', 'order_execution_projection')"
                                + " or c.oid in (select relid from pg_partition_tree('order_events'))")) {
            row.next();
            return row.getLong(1);
        } catch (SQLException e) {
            System.out.println("No storage figure: cannot read table sizes from " + dbUrl + ": " + e.getMessage());
            return null;
        }
    }

    private void close(String orderId) throws IOException, InterruptedException {
        String body = """
                {"type":"OrderCloseCmd","version":"1.0.0","orderId":"%s","text":"load suite retention pass"}""".formatted(orderId);
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/command/execute"))
                        .header("Content-Type", "application/json")
                        .header("Authorization", opsTokens.authorization())
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("Close " + orderId + " answered " + response.statusCode() + ": " + response.body());
        }
    }

    /** Waits until every one of the orders is CLOSED (or already archived: no row left). */
    private void awaitClosed(List<String> orderIds) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        try (Connection db = DriverManager.getConnection(dbUrl, dbUser, dbPassword);
                java.sql.PreparedStatement query = db.prepareStatement(
                        "select count(*) from orders where order_id = any(?) and state <> 'CLOSED'")) {
            query.setArray(1, db.createArrayOf("varchar", orderIds.toArray()));
            while (true) {
                try (ResultSet row = query.executeQuery()) {
                    row.next();
                    if (row.getLong(1) == 0) {
                        return;
                    }
                    if (System.nanoTime() > deadline) {
                        throw new AssertionError(row.getLong(1) + " order(s) not CLOSED after " + timeout);
                    }
                }
                Thread.sleep(500);
            }
        }
    }

    /** Waits until oms-core has archived every one of the orders (no row left in orders). */
    private void awaitArchived(List<String> orderIds) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        try (Connection db = DriverManager.getConnection(dbUrl, dbUser, dbPassword);
                java.sql.PreparedStatement query = db.prepareStatement("select count(*) from orders where order_id = any(?)")) {
            query.setArray(1, db.createArrayOf("varchar", orderIds.toArray()));
            while (true) {
                try (ResultSet row = query.executeQuery()) {
                    row.next();
                    if (row.getLong(1) == 0) {
                        return;
                    }
                    if (System.nanoTime() > deadline) {
                        throw new AssertionError(row.getLong(1) + " order(s) not archived after " + timeout
                                + ": is oms-core running with OMS_RETENTION_CLOSED_ORDER_DAYS=0 and the replica on?");
                    }
                }
                Thread.sleep(500);
            }
        }
    }

    /** The database's current WAL position, or null when it cannot be read: the report then says n/a. */
    private String walPosition() {
        try (Connection db = DriverManager.getConnection(dbUrl, dbUser, dbPassword);
                Statement statement = db.createStatement();
                ResultSet row = statement.executeQuery("select pg_current_wal_lsn()::text")) {
            row.next();
            return row.getString(1);
        } catch (SQLException e) {
            System.out.println("No WAL figure: cannot read the WAL position from " + dbUrl + ": " + e.getMessage());
            return null;
        }
    }

    /** WAL bytes written since the given position, or null without one. */
    private Long walBytesSince(String start) {
        if (start == null) {
            return null;
        }
        try (Connection db = DriverManager.getConnection(dbUrl, dbUser, dbPassword);
                var statement = db.prepareStatement("select pg_wal_lsn_diff(pg_current_wal_lsn(), ?::pg_lsn)::bigint")) {
            statement.setString(1, start);
            try (ResultSet row = statement.executeQuery()) {
                row.next();
                return row.getLong(1);
            }
        } catch (SQLException e) {
            System.out.println("No WAL figure: " + e.getMessage());
            return null;
        }
    }

    private PrometheusSnapshot scrape() throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/actuator/prometheus"))
                        .header("Authorization", opsTokens.authorization()).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("/actuator/prometheus answered " + response.statusCode());
        }
        return PrometheusSnapshot.parse(response.body());
    }

    private static Double millis(Double seconds) {
        return seconds == null ? null : seconds * 1000;
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
