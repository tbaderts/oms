package org.omslab.core.load;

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
 *
 * <p>SPEC-0101: it records the run's provenance (commit, tree state, images), waits until the
 * asynchronous leg is idle, samples each hop's backlog during the run (outbox pending rows, and the
 * simulator's and oms-core's consumer lag through a read-only Kafka Admin client), reads each hop's
 * processed count from oms-core's and the simulator's {@code /actuator/metrics}, and states the run's
 * limiting hop and whether it is a valid baseline run. A refused create is recorded with its reason,
 * not thrown.
 * The SLA timers' percentiles need histogram buckets, which only Mimir has (SPEC-0168): the run stops
 * before its first order when {@code OMS_LOAD_MIMIR_URL} does not answer, and waits after its last one
 * until the services' next push has arrived.
 * Settings: {@code OMS_LOAD_RUN_LABEL}, {@code OMS_LOAD_SIMULATOR_URL}, {@code OMS_LOAD_SAMPLE_MS},
 * {@code OMS_LOAD_RETENTION} ({@code false} skips the retention pass), {@code OMS_LOAD_KAFKA_BOOTSTRAP},
 * {@code OMS_LOAD_SIM_GROUP}, {@code OMS_LOAD_ORDERS_TOPIC}, {@code OMS_LOAD_CORE_GROUP} and
 * {@code OMS_LOAD_COMMANDS_TOPIC}, with the compose stack's values as defaults.
 */
@EnabledIfEnvironmentVariable(named = "OMS_LOAD_SUITE", matches = "true")
class LoadSuiteRunnerTest {

    /** The order SLA timers, by meter name. The report names them as their series in Mimir. */
    static final List<String> SLA_TIMERS = List.of(
            "oms.order.time_to_ack",
            "oms.order.oms_processing_time",
            "oms.order.market_round_trip",
            "oms.order.time_to_market");

    /** What the report reads from oms-core besides the SLA timers. */
    private static final List<String> CORE_COUNTERS = List.of("oms.commands.consumed", "oms.outbox.publish");

    /** Four pushes of the services' metrics (every 15 s). */
    private static final Duration PUSH_TIMEOUT = Duration.ofSeconds(60);
    /** Before the run also longer than the five minutes for which Mimir returns a series that has ended. */
    private static final Duration STALE_TIMEOUT = Duration.ofMinutes(6);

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
    // OrderCloseCmd and /actuator/metrics need oms-ops (SPEC-0098).
    private final DevTokenClient opsTokens = DevTokenClient.ops(http,
            env("OMS_LOAD_TOKEN_URI", "http://localhost:8180/realms/oms/protocol/openid-connect/token"),
            env("OMS_LOAD_OPS_CLIENT_ID", "oms-ops-dev"),
            env("OMS_LOAD_OPS_CLIENT_SECRET", "dev-ops-secret"),
            System.getenv("OMS_LOAD_OPS_TOKEN"));

    // SPEC-0101: the run's label, the simulator's metrics, and the two consumer groups' lag.
    private final String runLabel = System.getenv("OMS_LOAD_RUN_LABEL");
    private final String simulatorUrl = env("OMS_LOAD_SIMULATOR_URL", "http://localhost:8094");
    private final ActuatorMetrics core = new ActuatorMetrics(http, baseUrl, this::opsAuthorization);
    private final ActuatorMetrics simulator = new ActuatorMetrics(http, simulatorUrl, null); // its actuator is open
    private final MimirHistograms mimir = new MimirHistograms(http, env("OMS_LOAD_MIMIR_URL", "http://localhost:9009/prometheus"));
    private final Duration sampleInterval = Duration.ofMillis(Long.parseLong(
            env("OMS_LOAD_SAMPLE_MS", String.valueOf(HopSampler.DEFAULT_INTERVAL.toMillis()))));
    private final boolean retention = !"false".equalsIgnoreCase(env("OMS_LOAD_RETENTION", "true"));
    private final String kafkaBootstrap = env("OMS_LOAD_KAFKA_BOOTSTRAP", "localhost:9092");
    private final String simulatorGroup = env("OMS_LOAD_SIM_GROUP", "exchange-simulator");
    private final String ordersTopic = env("OMS_LOAD_ORDERS_TOPIC", "oms_orders");
    private final String coreGroup = env("OMS_LOAD_CORE_GROUP", "orders-group");
    private final String commandsTopic = env("OMS_LOAD_COMMANDS_TOPIC", "commands");

    /** A create's outcome: the order id, or the reason it was refused. */
    private record Created(String orderId, String refusal) {}

    /** The orders' final outcomes: per state how many, and per {@code "<state>: <reason>"} how many. */
    private record Outcomes(Map<String, Long> finalStates, Map<String, Long> notTerminalAndRefused,
            Map<String, Long> reasons) {}

    /** oms-core's counters at one moment. */
    private record CoreCounts(long applied, long consumed, long published, long publishedOrders) {}

    /** The simulator's counters at one moment. */
    private record SimulatorCounts(long received, long acks, long fills) {}

    @Test
    void runsScriptedFlowAndWritesReport() throws Exception {
        mimir.requireReachable();
        mimir.awaitInstance(core.gauge("process.start.time"), PUSH_TIMEOUT, Duration.ofSeconds(1));
        String run = UUID.randomUUID().toString().substring(0, 8);
        Provenance provenance = Provenance.capture();
        try (KafkaLag lag = KafkaLag.connect(kafkaBootstrap)) {
            HopSampler sampler = new HopSampler(
                    () -> Math.round(core.gauge("oms.outbox.pending")),
                    () -> core.gauge("oms.outbox.oldest.age"),
                    () -> lag.lag(simulatorGroup, ordersTopic),
                    () -> lag.lag(coreGroup, commandsTopic),
                    sampleInterval);
            boolean idleAtStart = sampler.awaitIdle(HopSampler.DEFAULT_IDLE_TIMEOUT);
            if (!idleAtStart) {
                System.out.println("The stack was not idle at the start: " + sampler.sample());
            }
            runMeasured(run, provenance, sampler, idleAtStart);
        }
    }

    private void runMeasured(String run, Provenance provenance, HopSampler sampler, boolean idleAtStart) throws Exception {
        HistogramSnapshot latenciesBefore = slaHistograms(STALE_TIMEOUT);
        CoreCounts before = coreCounts();
        SimulatorCounts simulatorBefore = simulatorCounts();
        String walBefore = walPosition();
        Long historyBytesBefore = historyBytes();

        Instant startedAt = Instant.now();
        long start = System.nanoTime();
        sampler.start();
        List<Created> created = submitOrders(run);
        List<String> orderIds = created.stream().map(Created::orderId).filter(java.util.Objects::nonNull).toList();
        Outcomes outcomes = awaitTerminal(orderIds);
        Duration duration = Duration.ofNanos(System.nanoTime() - start);
        List<HopSampler.HopSample> samples = sampler.stop();

        // Figures that are missing make the run invalid, but the report with the rest is still written.
        List<String> missingFigures = new java.util.ArrayList<>();
        CoreCounts after = orElse(before, this::coreCounts, "oms-core counters", missingFigures);
        SimulatorCounts simulatorAfter = simulatorCounts();
        Long walBytes = walBytesSince(walBefore);
        missingFigures.addAll(orElse(List.of(), this::missingMeters, "list of oms-core's meters", missingFigures));
        HistogramSnapshot latenciesAfter = orElse(null, () -> slaHistograms(PUSH_TIMEOUT), "latencies", missingFigures);
        long consumed = after.applied() - before.applied();
        Map<String, Long> finalStates = outcomes.finalStates();

        // Every outcome other than FILLED, refused creates included, with the reasons (AC-3).
        Map<String, Long> nonFilled = new TreeMap<>(finalStates);
        nonFilled.remove("FILLED");
        nonFilled.putAll(outcomes.notTerminalAndRefused());
        Map<String, Long> nonFilledReasons = new TreeMap<>(outcomes.reasons());
        created.stream().filter(c -> c.refusal() != null).forEach(c -> {
            nonFilled.merge(LoadReport.REFUSED, 1L, Long::sum);
            nonFilledReasons.merge(LoadReport.REFUSED + ": " + c.refusal(), 1L, Long::sum);
        });
        Map<String, Long> allOutcomes = new TreeMap<>(nonFilled);
        allOutcomes.put("FILLED", finalStates.getOrDefault("FILLED", 0L));

        List<HopFigures> hops = hops(before, after, simulatorBefore, simulatorAfter, duration, samples);
        LimitingHopRule.Verdict verdict = LimitingHopRule.decide(hops);
        List<String> invalidReasons = new java.util.ArrayList<>(
                LoadReport.invalidReasons(provenance, orders, allOutcomes, consumed, fillSlices, idleAtStart));
        invalidReasons.addAll(missingFigures);

        Map<String, LoadReport.Percentiles> latencies = new LinkedHashMap<>();
        for (String timer : latenciesAfter == null ? List.<String>of() : SLA_TIMERS) {
            String histogram = MimirHistograms.series(timer);
            latencies.put(histogram, new LoadReport.Percentiles(
                    HistogramSnapshot.countBetween(latenciesBefore, latenciesAfter, histogram),
                    HistogramSnapshot.quantileBetween(latenciesBefore, latenciesAfter, histogram, 0.50),
                    HistogramSnapshot.quantileBetween(latenciesBefore, latenciesAfter, histogram, 0.95),
                    HistogramSnapshot.quantileBetween(latenciesBefore, latenciesAfter, histogram, 0.99)));
        }

        LoadReport report = new LoadReport(startedAt, baseUrl, orders, concurrency, fillSlices, duration,
                orderIds.size() + consumed, walBytes, latencies, finalStates,
                runLabel, provenance, hops, verdict, nonFilled, nonFilledReasons, invalidReasons);
        Path file = LoadReportWriter.write(report, reportDir);
        System.out.println("Load report written to " + file.toAbsolutePath());
        System.out.println(LoadReportWriter.render(report));
        if (retention) {
            measureRetention(orderIds, historyBytesBefore, walBefore);
        }

        assertEquals(orders, orderIds.size(), "every create was applied: " + nonFilledReasons);
        assertTrue(outcomes.notTerminalAndRefused().isEmpty(), "every order terminal: " + outcomes.notTerminalAndRefused());
        assertTrue(Files.exists(file));
        assertEquals(List.of(), missingFigures, "every figure could be read");
        // The report states fillSlices from OMS_LOAD_FILL_SLICES; the simulator's own setting decides
        // what happened. Each filled order costs one accept plus one command per slice from Kafka, so a
        // mismatch (or other traffic on the stack) shows here and the report is not a valid baseline.
        long filled = finalStates.getOrDefault("FILLED", 0L);
        assertEquals(filled * (1 + fillSlices), consumed,
                "Kafka commands applied do not match " + filled + " filled orders x (1 accept + " + fillSlices
                        + " fill slices): set OMS_LOAD_FILL_SLICES to the simulator's SIMULATOR_FILL_SLICES,"
                        + " and run on an otherwise idle stack");
    }

    /** The three hops of the asynchronous leg over the run, upstream to downstream (SPEC-0101 AC-4). */
    private List<HopFigures> hops(CoreCounts before, CoreCounts after, SimulatorCounts simulatorBefore,
            SimulatorCounts simulatorAfter, Duration duration, List<HopSampler.HopSample> samples) {
        String sampled = ", sampled every " + sampleInterval.toMillis() + " ms";
        long published = after.published() - before.published();
        long publishedOrders = after.publishedOrders() - before.publishedOrders();
        Double oldestPeak = samples.stream().map(HopSampler.HopSample::outboxOldestAgeSeconds)
                .filter(java.util.Objects::nonNull).max(Double::compare).orElse(null);
        Double oldestEnd = samples.isEmpty() ? null : samples.getLast().outboxOldestAgeSeconds();
        HopFigures relay = HopFigures.of(HopFigures.Hop.OUTBOX_RELAY, published, duration, samples,
                HopSampler.HopSample::outboxPending,
                "Δ oms.outbox.publish count (oms-core /actuator/metrics), all topics",
                "gauge oms.outbox.pending (oms-core /actuator/metrics)" + sampled,
                String.format(java.util.Locale.ROOT, "%d to %s; oldest age peak %s s, end %s s", publishedOrders,
                        ordersTopic, oldestPeak == null ? "n/a" : String.format(java.util.Locale.ROOT, "%.2f", oldestPeak),
                        oldestEnd == null ? "n/a" : String.format(java.util.Locale.ROOT, "%.2f", oldestEnd)));
        HopFigures venue;
        if (simulatorBefore == null || simulatorAfter == null) {
            venue = HopFigures.of(HopFigures.Hop.EXCHANGE_SIMULATOR, 0, duration, samples, HopSampler.HopSample::ordersLag,
                    "n/a: " + simulatorUrl + "/actuator/metrics unreadable",
                    "lag of group " + simulatorGroup + " on " + ordersTopic + " (Kafka AdminClient, " + kafkaBootstrap + ")" + sampled,
                    null);
        } else {
            long received = simulatorAfter.received() - simulatorBefore.received();
            long acks = simulatorAfter.acks() - simulatorBefore.acks();
            long fills = simulatorAfter.fills() - simulatorBefore.fills();
            venue = HopFigures.of(HopFigures.Hop.EXCHANGE_SIMULATOR, received, duration, samples,
                    HopSampler.HopSample::ordersLag,
                    "Δ simulator.orders.received (simulator /actuator/metrics)",
                    "lag of group " + simulatorGroup + " on " + ordersTopic + " (Kafka AdminClient, " + kafkaBootstrap + ")" + sampled,
                    "output: " + acks + " acks + " + fills + " fills (simulator.acks, simulator.executions)");
        }
        long consumedAll = after.consumed() - before.consumed();
        HopFigures consumer = HopFigures.of(HopFigures.Hop.COMMAND_CONSUMER, consumedAll, duration, samples,
                HopSampler.HopSample::commandsLag,
                "Δ oms.commands.consumed, all outcomes (oms-core /actuator/metrics)",
                "lag of group " + coreGroup + " on " + commandsTopic + " (Kafka AdminClient, " + kafkaBootstrap + ")" + sampled,
                null);
        return List.of(relay, venue, consumer);
    }

    private List<Created> submitOrders(String run) throws Exception {
        List<Created> created = Collections.synchronizedList(new ArrayList<>());
        try (ExecutorService pool = Executors.newFixedThreadPool(concurrency)) {
            List<Future<?>> submitted = new ArrayList<>();
            for (int i = 0; i < orders; i++) {
                String clOrdId = "LOAD-" + run + "-" + i;
                submitted.add(pool.submit(() -> {
                    created.add(create(clOrdId));
                    return null;
                }));
            }
            for (Future<?> future : submitted) {
                future.get();
            }
        }
        return created;
    }

    /** Submits one order; a refused create is recorded with its Problem detail, not thrown (SPEC-0101 AC-3). */
    private Created create(String clOrdId) throws IOException, InterruptedException {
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
            return new Created(null, response.statusCode() + " " + problem(response.body()));
        }
        return new Created(JSON.readTree(response.body()).get("id").asString(), null);
    }

    /** A Problem's detail, else its title, else the body itself (shortened). */
    private static String problem(String body) {
        try {
            JsonNode problem = JSON.readTree(body);
            for (String field : List.of("detail", "title")) {
                JsonNode value = problem.get(field);
                if (value != null && !value.isNull() && !value.asString().isBlank()) {
                    return value.asString();
                }
            }
        } catch (RuntimeException e) {
            // not JSON: fall through
        }
        String text = body == null ? "" : body.strip();
        return text.length() > 200 ? text.substring(0, 200) : text;
    }

    /**
     * Polls until every order is terminal or the timeout passes. Returns per terminal state how many,
     * the orders still open as {@code NOT_TERMINAL}, and for every order not FILLED its reason.
     */
    private Outcomes awaitTerminal(List<String> orderIds) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        Map<String, JsonNode> terminal = new LinkedHashMap<>();
        List<String> open = new ArrayList<>(orderIds);
        while (!open.isEmpty() && System.nanoTime() <= deadline) {
            List<String> stillOpen = new ArrayList<>();
            for (String orderId : open) {
                JsonNode order = orderOf(orderId);
                String state = stateOf(order);
                if (state != null && TERMINAL.contains(state)) {
                    terminal.put(orderId, order);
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
        Map<String, Long> reasons = new TreeMap<>();
        for (JsonNode order : terminal.values()) {
            String state = stateOf(order);
            counts.merge(state, 1L, Long::sum);
            if (!"FILLED".equals(state)) {
                reasons.merge(state + ": " + reasonOf(order), 1L, Long::sum);
            }
        }
        Map<String, Long> notTerminal = new TreeMap<>();
        if (!open.isEmpty()) {
            System.out.println(open.size() + " order(s) not terminal after " + timeout + ", e.g. " + open.getFirst());
            notTerminal.put(LoadReport.NOT_TERMINAL, (long) open.size());
            reasons.put(LoadReport.NOT_TERMINAL + ": not terminal after " + timeout, (long) open.size());
        }
        return new Outcomes(counts, notTerminal, reasons);
    }

    private JsonNode orderOf(String orderId) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/query/orders/" + orderId))
                        .header("Authorization", tokens.authorization()).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        return response.statusCode() == 200 ? JSON.readTree(response.body()) : null;
    }

    private static String stateOf(JsonNode order) {
        JsonNode state = order == null ? null : order.get("state");
        return state == null || state.isNull() ? null : state.asString();
    }

    /** Why a terminal order is not FILLED: the venue's rejectReason, else the order's text. */
    private static String reasonOf(JsonNode order) {
        for (String field : List.of("rejectReason", "text")) {
            JsonNode value = order.get(field);
            if (value != null && !value.isNull() && !value.asString().isBlank()) {
                return value.asString();
            }
        }
        return "no reason given";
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
                {"type":"OrderCloseCmd","version":"1.0.0","commandId":"load-close-%1$s","orderId":"%1$s","text":"load suite retention pass"}""".formatted(orderId);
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

    /** Zero for a meter that does not exist: these register on first use; see {@link #missingMeters}. */
    private CoreCounts coreCounts() {
        return new CoreCounts(
                core.countOrZero("oms.commands.consumed", Map.of("outcome", "applied")),
                core.countOrZero("oms.commands.consumed", Map.of()),
                core.countOrZero("oms.outbox.publish", Map.of()),
                core.countOrZero("oms.outbox.publish", Map.of("topic", ordersTopic)));
    }

    /** The reading, or the fallback when it fails, which is then noted as a missing figure. */
    private static <T> T orElse(T fallback, java.util.function.Supplier<T> reading, String what, List<String> missingFigures) {
        try {
            return reading.get();
        } catch (RuntimeException e) {
            missingFigures.add("no " + what + ": " + e.getMessage());
            return fallback;
        }
    }

    /** The meters oms-core should have after a run and does not: renamed, or nothing was processed. */
    private List<String> missingMeters() {
        return java.util.stream.Stream.concat(CORE_COUNTERS.stream(), SLA_TIMERS.stream())
                .filter(name -> !core.has(name))
                .map(name -> "oms-core has no meter " + name)
                .toList();
    }

    /** The exchange simulator's counters, which it registers at start; null when they cannot be read. */
    private SimulatorCounts simulatorCounts() {
        try {
            return new SimulatorCounts(
                    simulator.count("simulator.orders.received", Map.of()),
                    simulator.count("simulator.acks", Map.of()),
                    simulator.count("simulator.executions", Map.of()));
        } catch (java.io.UncheckedIOException | IllegalStateException e) {
            System.out.println("No simulator figures: " + e.getMessage());
            return null;
        }
    }

    /** The SLA timers' histograms from Mimir, once they hold exactly the observations oms-core counts. */
    private HistogramSnapshot slaHistograms(Duration timeout) {
        return mimir.awaitCounts(
                () -> SLA_TIMERS.stream().collect(java.util.stream.Collectors.toMap(t -> t, t -> core.countOrZero(t, Map.of()))),
                timeout, Duration.ofSeconds(1));
    }

    private String opsAuthorization() {
        try {
            return opsTokens.authorization();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
