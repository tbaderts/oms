package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0138: a MARKET create gets its reference price before its database transaction begins, so a
 * slow price service holds no connection, and a circuit breaker stops calling a price service that
 * keeps failing.
 *
 * <p>The world here is its own (database, command topic, consumer group), with a pool of exactly one
 * connection. If a create held that connection while it waited for its price, a fill sent meanwhile
 * would wait for it. The price service is a JDK {@link HttpServer} whose answer each test sets:
 * a quote after a delay, an error status, or "no quote". The circuit opens after 2 failures and
 * stays open for 2 s. Every circuit test leaves it closed again.
 */
@ExtendWith(OutputCaptureExtension.class)
class ReferencePriceOutsideTransactionIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final int THRESHOLD = 2;
    private static final Duration OPEN_FOR = Duration.ofSeconds(2);
    private static final Duration PRICE_DELAY = Duration.ofSeconds(2);
    private static final String GAUGE = "oms.pretrade.price_service.circuit_open";

    /** What the price service answers: status, quoted last (for 200), delay. */
    private record Answer(int status, BigDecimal last, Duration delay) {
    }

    private static final AtomicReference<Answer> ANSWER = new AtomicReference<>();
    private static final AtomicInteger REQUESTS = new AtomicInteger();
    private static final Semaphore ARRIVED = new Semaphore(0);
    private static final HttpServer PRICE_SERVICE = startPriceService();

    private static HttpServer startPriceService() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool());
            server.createContext("/api/market-data/quotes/", ReferencePriceOutsideTransactionIntegrationTest::answer);
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void answer(HttpExchange exchange) throws IOException {
        REQUESTS.incrementAndGet();
        ARRIVED.release();
        Answer answer = ANSWER.get();
        try {
            Thread.sleep(answer.delay().toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (answer.status() == 200) {
            String symbol = exchange.getRequestURI().getPath().substring("/api/market-data/quotes/".length());
            byte[] body = ("{\"symbol\":\"" + symbol + "\",\"source\":\"END_OF_DAY\",\"last\":" + answer.last().toPlainString() + "}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        } else {
            exchange.sendResponseHeaders(answer.status(), -1);
        }
        exchange.close();
    }

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("pricefetch", "commands-price-fetch");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-price-fetch");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "1");
        registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
        registry.add("oms.test.stub-reference-prices", () -> "false");
        registry.add("oms.pre-trade.price-service.url", () -> "http://127.0.0.1:" + PRICE_SERVICE.getAddress().getPort());
        registry.add("OMS_PRICE_SERVICE_CIRCUIT_FAILURES", () -> String.valueOf(THRESHOLD));
        registry.add("OMS_PRICE_SERVICE_CIRCUIT_OPEN_FOR", () -> OPEN_FOR.toMillis() + "ms");
    }

    @AfterAll
    static void stopPriceService() {
        PRICE_SERVICE.stop(0);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired MeterRegistry meterRegistry;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private String account;

    @BeforeEach
    void setUp() {
        ANSWER.set(quoted(new BigDecimal("170"), Duration.ZERO));
        ARRIVED.drainPermits();
        account = ReferenceDataFixtures.activeAccount(jdbc, "ACC-PF-" + UUID.randomUUID());
    }

    @AfterEach
    void stopWorker() {
        worker.shutdownNow();
    }

    /** AC-1: while a REST MARKET create waits for its price, it holds no connection: a fill gets through. */
    @Test
    void restMarketCreateHoldsNoConnectionWhileItWaitsForItsPrice() throws Exception {
        String orderId = createLiveOrder();
        ANSWER.set(quoted(new BigDecimal("170"), PRICE_DELAY));
        String clOrdId = "CL-PF-" + UUID.randomUUID();

        Future<MockHttpServletResponse> create = worker.submit(() -> execute(marketCreate(clOrdId)).answer());
        assertThat(ARRIVED.tryAcquire(10, TimeUnit.SECONDS)).as("the create asked for its price").isTrue();
        Timed fill = execute(fillJson(orderId + "-E1", orderId));

        assertThat(fill.answer().getStatus()).as(fill.answer().getContentAsString()).isBetween(200, 299);
        assertThat(fill.took()).as("the fill did not wait for the create's connection").isLessThan(Duration.ofSeconds(1));
        MockHttpServletResponse created = create.get(10, TimeUnit.SECONDS);
        assertThat(created.getStatus()).as(created.getContentAsString()).isBetween(200, 299);
        assertThat(referencePx(clOrdId)).isEqualByComparingTo("170");
    }

    /** AC-2: the same for a create that arrives over Kafka. */
    @Test
    void kafkaMarketCreateHoldsNoConnectionWhileItWaitsForItsPrice() throws Exception {
        String orderId = createLiveOrder();
        ANSWER.set(quoted(new BigDecimal("170"), PRICE_DELAY));
        String clOrdId = "CL-PF-" + UUID.randomUUID();
        var create = new org.omslab.common.model.msg.OrderCreateCmd(TestCommands.header(), org.omslab.common.model.msg.Order.newBuilder()
                .setClOrdId(clOrdId)
                .setSessionId("SES-PF")
                .setAccount(account)
                .setSymbol("AAPL")
                .setSide(org.omslab.common.model.msg.Side.BUY)
                .setOrdType(org.omslab.common.model.msg.OrdType.MARKET)
                .setOrderQty(new BigDecimal("10.00000000"))
                .build());

        send(clOrdId, create);
        assertThat(ARRIVED.tryAcquire(30, TimeUnit.SECONDS)).as("the create asked for its price").isTrue();
        Timed fill = execute(fillJson(orderId + "-E1", orderId));

        assertThat(fill.answer().getStatus()).as(fill.answer().getContentAsString()).isBetween(200, 299);
        assertThat(fill.took()).as("the fill did not wait for the create's connection").isLessThan(Duration.ofSeconds(1));
        awaitUntil(() -> orders(clOrdId) == 1, "the Kafka create stored");
        assertThat(referencePx(clOrdId)).isEqualByComparingTo("170");
    }

    /**
     * AC-4: after the threshold of failures the circuit opens; a MARKET create is then refused at once
     * with the usual refusal, and the price service is not asked.
     */
    @Test
    void circuitOpensAndRefusesWithoutACall(CapturedOutput output) throws Exception {
        ANSWER.set(new Answer(500, null, Duration.ZERO));
        double refusalsBefore = noReferencePriceRefusals();
        for (int i = 0; i < THRESHOLD; i++) {
            assertRefused(execute(marketCreate("CL-PF-" + UUID.randomUUID())), "the price service is unavailable");
        }
        int requestsBefore = REQUESTS.get();

        Timed refused = execute(marketCreate("CL-PF-" + UUID.randomUUID()));

        assertRefused(refused, "No reference price is available for AAPL: the price service is unavailable");
        assertThat(refused.took()).as("refused at once").isLessThan(Duration.ofMillis(200));
        assertThat(REQUESTS.get()).as("the price service was not asked").isEqualTo(requestsBefore);
        assertThat(noReferencePriceRefusals()).isEqualTo(refusalsBefore + THRESHOLD + 1);
        assertThat(circuitGauge()).as("the gauge reads open").isEqualTo(1.0);
        assertThat(output.getOut()).contains("Price service circuit opened");

        closeTheCircuit();
    }

    /** AC-5: after the open period one trial call is made; its success closes the circuit. */
    @Test
    void circuitClosesAfterASuccessfulTrial(CapturedOutput output) throws Exception {
        ANSWER.set(new Answer(500, null, Duration.ZERO));
        for (int i = 0; i < THRESHOLD; i++) {
            execute(marketCreate("CL-PF-" + UUID.randomUUID()));
        }
        assertThat(circuitGauge()).isEqualTo(1.0);
        ANSWER.set(quoted(new BigDecimal("170"), Duration.ZERO));
        Thread.sleep(OPEN_FOR.plusMillis(200).toMillis());
        int requestsBefore = REQUESTS.get();
        String trial = "CL-PF-" + UUID.randomUUID();

        assertThat(execute(marketCreate(trial)).answer().getStatus()).isBetween(200, 299);

        assertThat(REQUESTS.get()).as("one trial call").isEqualTo(requestsBefore + 1);
        assertThat(referencePx(trial)).isEqualByComparingTo("170");
        assertThat(circuitGauge()).as("the gauge reads closed").isEqualTo(0.0);
        assertThat(output.getOut()).contains("Price service circuit closed");
        assertThat(execute(marketCreate("CL-PF-" + UUID.randomUUID())).answer().getStatus()).isBetween(200, 299);
        assertThat(REQUESTS.get()).as("the next create calls normally").isEqualTo(requestsBefore + 2);
    }

    /** AC-6: "no quote" is an answer, not a failure: it never opens the circuit. */
    @Test
    void noQuoteNeverOpensTheCircuit() throws Exception {
        ANSWER.set(new Answer(404, null, Duration.ZERO));
        int requestsBefore = REQUESTS.get();

        for (int i = 0; i <= THRESHOLD; i++) {
            assertRefused(execute(marketCreate("CL-PF-" + UUID.randomUUID())), "No reference price is available for AAPL: the price service has no quote");
        }

        assertThat(REQUESTS.get()).as("every create asked").isEqualTo(requestsBefore + THRESHOLD + 1);
        assertThat(circuitGauge()).isEqualTo(0.0);
    }

    // -- helpers --

    private static Answer quoted(BigDecimal last, Duration delay) {
        return new Answer(200, last, delay);
    }

    /** Waits out the open period and lets a successful trial through, so the next test starts closed. */
    private void closeTheCircuit() throws Exception {
        ANSWER.set(quoted(new BigDecimal("170"), Duration.ZERO));
        Thread.sleep(OPEN_FOR.plusMillis(200).toMillis());
        assertThat(execute(marketCreate("CL-PF-" + UUID.randomUUID())).answer().getStatus()).isBetween(200, 299);
        assertThat(circuitGauge()).isEqualTo(0.0);
    }

    private static void assertRefused(Timed timed, String message) throws Exception {
        String body = timed.answer().getContentAsString();
        assertThat(timed.answer().getStatus()).as(body).isEqualTo(400);
        assertThat(JsonPath.<String>read(body, "$.message")).contains(message);
    }

    private String marketCreate(String clOrdId) {
        return "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{"
                + "\"sessionId\":\"SES-PF\",\"clOrdId\":\"" + clOrdId + "\",\"account\":\"" + account + "\","
                + "\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"MARKET\",\"orderQty\":10,\"timeInForce\":\"DAY\"}}";
    }

    private static String fillJson(String execId, String orderId) {
        return "{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"apiVersion\":\"1.0.0\",\"execution\":{"
                + "\"symbol\":\"AAPL\",\"execId\":\"" + execId + "\",\"orderId\":\"" + orderId + "\","
                + "\"lastQty\":10,\"lastPx\":170,\"execType\":\"F\",\"lastMkt\":\"XSIM\"}}";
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

    private int orders(String clOrdId) {
        return jdbc.queryForObject("select count(*) from orders where cl_ord_id = ?", Integer.class, clOrdId);
    }

    private BigDecimal referencePx(String clOrdId) {
        return jdbc.queryForObject("select reference_px from orders where cl_ord_id = ?", BigDecimal.class, clOrdId);
    }

    private double noReferencePriceRefusals() {
        return meterRegistry.find("oms.pretrade.limit.refusals").tag("limit", "no_reference_price").counters().stream()
                .mapToDouble(counter -> counter.count()).sum();
    }

    private double circuitGauge() {
        Gauge gauge = meterRegistry.find(GAUGE).gauge();
        return gauge == null ? Double.NaN : gauge.value();
    }
}
