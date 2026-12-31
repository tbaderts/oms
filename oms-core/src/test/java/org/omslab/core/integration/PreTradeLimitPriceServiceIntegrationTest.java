package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;

/**
 * SPEC-0103 AC-6 with the real price-service client and its configured timeouts (connect 1 s, read 3 s):
 * a MARKET order is refused within 5 s, with nothing written, when the price service never answers
 * or has no quote. The price service is a JDK {@link HttpServer}: INTC never answers, everything else
 * is a 404.
 */
@TestPropertySource(properties = "oms.test.stub-reference-prices=false")
class PreTradeLimitPriceServiceIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    private static final CountDownLatch RELEASE = new CountDownLatch(1);
    private static final HttpServer PRICE_SERVICE = startPriceService();

    @Autowired WebApplicationContext webApplicationContext;
    @Autowired JdbcTemplate jdbc;

    private MockMvc mockMvc;
    private String account;

    private static HttpServer startPriceService() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool());
            server.createContext("/api/market-data/quotes/", exchange -> {
                if (exchange.getRequestURI().getPath().endsWith("/INTC")) {
                    try {
                        RELEASE.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void priceService(DynamicPropertyRegistry registry) {
        registry.add("oms.pre-trade.price-service.url",
                () -> "http://127.0.0.1:" + PRICE_SERVICE.getAddress().getPort());
    }

    @AfterAll
    static void stopPriceService() {
        RELEASE.countDown();
        PRICE_SERVICE.stop(0);
    }

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        account = ReferenceDataFixtures.activeAccount(jdbc, "ACC-PTL-PS-" + UUID.randomUUID());
    }

    @Test
    void marketOrderRefusedWhenPriceServiceSilent() throws Exception {
        assertRefusedWithinFiveSeconds("INTC", "No reference price is available for INTC: the price service is unavailable");
    }

    @Test
    void marketOrderRefusedWhenPriceServiceHasNoQuote() throws Exception {
        assertRefusedWithinFiveSeconds("IBM", "No reference price is available for IBM: the price service has no quote");
    }

    private void assertRefusedWithinFiveSeconds(String symbol, String message) throws Exception {
        String clOrdId = "CL-PTL-PS-" + UUID.randomUUID();
        String commandId = "CMD-PTL-PS-" + UUID.randomUUID();
        String correlationId = "COR-PTL-PS-" + UUID.randomUUID();
        String json = "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"" + commandId
                + "\",\"correlationId\":\"" + correlationId + "\",\"order\":{"
                + "\"sessionId\":\"SES-PTL-PS\",\"clOrdId\":\"" + clOrdId + "\",\"account\":\"" + account + "\","
                + "\"symbol\":\"" + symbol + "\",\"side\":\"BUY\",\"ordType\":\"MARKET\",\"orderQty\":10,"
                + "\"timeInForce\":\"DAY\"}}";

        long started = System.nanoTime();
        MockHttpServletResponse response = mockMvc
                .perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(json))
                .andReturn().getResponse();
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

        assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, "answered after " + elapsed);
        assertEquals(400, response.getStatus(), response.getContentAsString());
        assertEquals("FAILED", JsonPath.read(response.getContentAsString(), "$.status"));
        String actual = JsonPath.read(response.getContentAsString(), "$.message");
        assertTrue(actual.contains(message), actual);
        assertEquals(0, count("select count(*) from orders where cl_ord_id = ?", clOrdId), "no order");
        assertEquals(0, count("select count(*) from order_events where command_id = ?", commandId), "no event");
        assertEquals(0, count("select count(*) from outbox where correlation_id = ?", correlationId), "no outbox row");
    }

    private long count(String sql, Object... args) {
        Long count = jdbc.queryForObject(sql, Long.class, args);
        return count != null ? count : 0;
    }
}
