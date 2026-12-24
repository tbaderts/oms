package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.Execution;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.Order;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.Side;
import org.example.common.model.cmd.TimeInForce;
import org.example.oms.integration.AbstractKafkaPostgresIntegrationTest;
import org.example.oms.service.OutboxRelay;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.example.oms.service.command.CommandOrigin;
import org.example.oms.service.leadership.Leadership;
import org.example.oms.service.leadership.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0142: how fast the outbox relay publishes a backlog. Pauses the relay, applies orders with an
 * accept and three fills each until the outbox holds the wanted number of rows, releases the relay
 * and times the drain until the outbox is empty, five times over the same backlog.
 *
 * <p>Runs only on request, on a machine that does nothing else, one JVM per run:
 *
 * <pre>{@code
 * OMS_RELAY_BENCH=true OUTBOX_BATCH_SIZE=100 OMS_RELAY_BENCH_OUT=<file>.json \
 *   ./gradlew integrationTest --rerun --tests 'org.example.oms.load.OutboxRelayThroughputRunnerTest'
 * }</pre>
 *
 * <p>{@code --rerun}: Gradle does not see the variables, and would skip a second run as up to date.
 */
@EnabledIfEnvironmentVariable(named = "OMS_RELAY_BENCH", matches = "true")
class OutboxRelayThroughputRunnerTest extends AbstractKafkaPostgresIntegrationTest {

    static final int FILLS_PER_ORDER = 3;
    private static final int ROWS = 20_000;
    /** Drained before the measurement, so that every run measures warm code and warm connections. */
    private static final int WARM_UP_ROWS = 4_000;
    /** Drains of the same backlog; the median counts. */
    private static final int DRAINS = 5;
    private static final int WRITERS = 4;
    private static final int ORDERS_PER_ROUND = 100;
    private static final long PATIENCE_MS = 300_000;

    @Autowired private CommandDispatcher dispatcher;
    @Autowired private OutboxRelay relay;
    @Autowired private Leadership leadership;
    @Autowired private JdbcTemplate jdbc;
    @Value("${kafka.outbox.batch-size}") private int batchSize;

    @DynamicPropertySource
    static void ownWorld(DynamicPropertyRegistry registry) {
        isolate("relaybench", "commands-relaybench");
    }

    @Test
    void drainsABacklog() throws Exception {
        double loadBefore = ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage();
        until("this context leads the relay", () -> leadership.holds(Role.OUTBOX_RELAY));
        ListAppender<ILoggingEvent> relayLog = new ListAppender<>();
        relayLog.start();
        ((Logger) LoggerFactory.getLogger(OutboxRelay.class)).addAppender(relayLog);

        backlog(WARM_UP_ROWS);
        drain();
        relayLog.list.clear();
        int orders = backlog(ROWS);
        long rows = pending();
        // The same backlog again for each repetition: the pointers' events and executions stay.
        jdbc.execute("create table bench_backlog as select * from outbox");
        List<Double> seconds = new ArrayList<>();
        for (int i = 0; i < DRAINS; i++) {
            if (i > 0) {
                jdbc.update("insert into outbox select * from bench_backlog order by id");
                jdbc.execute("vacuum analyze outbox");
            }
            seconds.add(drain());
        }
        double median = seconds.stream().sorted().toList().get(DRAINS / 2);

        List<String> relayWarnings = List.copyOf(relayLog.list).stream().map(ILoggingEvent::getFormattedMessage).toList();
        long timedOut = relayWarnings.stream().filter(line -> line.startsWith("Outbox drain timed out")).count();
        Provenance provenance = Provenance.capture();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", rows);
        result.put("orders", orders);
        result.put("fillsPerOrder", FILLS_PER_ORDER);
        result.put("batchSize", batchSize);
        result.put("secondsPerDrain", seconds);
        result.put("messagesPerSecondPerDrain", seconds.stream().map(s -> Math.round(rows / s)).toList());
        result.put("messagesPerSecond", Math.round(rows / median)); // of the median drain
        result.put("timedOutDrains", timedOut);
        result.put("code", System.getenv().getOrDefault("OMS_RELAY_BENCH_CODE", "n/a"));
        result.put("loadAverageBefore", loadBefore);
        result.put("commit", provenance.gitSha());
        result.put("treeClean", provenance.treeClean());
        result.put("host", provenance.host());
        result.put("measuredAt", Instant.now().toString());
        String json = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build().writeValueAsString(result);
        Path out = Path.of(System.getenv().getOrDefault("OMS_RELAY_BENCH_OUT", "build/reports/relay-bench/batch-" + batchSize + ".json"));
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Files.writeString(out, json + System.lineSeparator());
        System.out.println("SPEC-0142 relay throughput: " + json);

        assertTrue(rows >= ROWS, "rows drained: " + rows);
        assertEquals(List.of(), relayWarnings, "the relay logged nothing at its default level");
    }

    /** Pauses the relay and builds a backlog of at least this many rows; returns its number of orders. */
    private int backlog(int rows) throws Exception {
        relay.stop();
        int orders = 0;
        try (ExecutorService writers = Executors.newFixedThreadPool(WRITERS)) {
            do {
                List<Future<?>> round = new ArrayList<>();
                for (int i = 0; i < ORDERS_PER_ROUND; i++) {
                    // One account per writer: creates of one account wait for each other.
                    String account = String.format("account-%02d", i % WRITERS + 1);
                    round.add(writers.submit(() -> filledOrder(account)));
                }
                for (Future<?> order : round) {
                    order.get();
                }
                orders += ORDERS_PER_ROUND;
            } while (pending() < rows);
        }
        return orders;
    }

    /** Releases the relay, returns the seconds until the outbox is empty, and pauses it again. */
    private double drain() throws Exception {
        long start = System.nanoTime();
        relay.start();
        until("the outbox is empty", () -> !Boolean.TRUE.equals(jdbc.queryForObject("select exists (select 1 from outbox)", Boolean.class)));
        double seconds = (System.nanoTime() - start) / 1e9;
        relay.stop();
        return seconds;
    }

    private long pending() {
        return jdbc.queryForObject("select count(*) from outbox", Long.class);
    }

    private void filledOrder(String account) {
        Order order = new Order()
                .clOrdId("CL-" + UUID.randomUUID()).sessionId("SES-BENCH").account(account).symbol("AAPL")
                .side(Side.BUY).ordType(OrdType.LIMIT).price(new BigDecimal("170")).orderQty(new BigDecimal("100"))
                .timeInForce(TimeInForce.DAY);
        String orderId = apply(new OrderCreateCmd().type("OrderCreateCmd").order(order)).orderId();
        apply(new OrderAcceptCmd().orderId(orderId).type("OrderAcceptCmd"));
        for (int fill = 1; fill <= FILLS_PER_ORDER; fill++) {
            apply(new ExecutionCreateCmd().type("ExecutionCreateCmd").execution(new Execution().symbol("AAPL")
                    .execId(orderId + "-E" + fill).orderId(orderId).lastQty(new BigDecimal("10"))
                    .lastPx(new BigDecimal("170")).execType("F")));
        }
    }

    private CommandDispatch apply(Command command) {
        CommandDispatch outcome = dispatcher.dispatch(command, CommandOrigin.rest(null, Instant.now()));
        if (!(outcome instanceof CommandDispatch.Applied)) {
            throw new IllegalStateException("not applied: " + outcome);
        }
        return outcome;
    }

    private static void until(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + PATIENCE_MS * 1_000_000;
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "timed out waiting until " + what);
            Thread.sleep(20);
        }
    }
}
