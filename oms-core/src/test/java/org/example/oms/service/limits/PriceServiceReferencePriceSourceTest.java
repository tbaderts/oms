package org.example.oms.service.limits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.example.oms.config.PriceServiceConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

/**
 * SPEC-0103 AC-5, AC-6: how the price service's answers become a reference price. A 404 or a quote
 * without a positive last is "no quote"; no connection, a server error or no answer within the read
 * timeout is "unavailable", within 5 s.
 */
class PriceServiceReferencePriceSourceTest {

    private HttpServer server;
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stop() {
        release.countDown();
        if (server != null) {
            server.stop(0);
        }
    }

    private String serve(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/api/market-data/quotes/", handler);
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static HttpHandler answer(int status, String body) {
        return exchange -> respond(exchange, status, body);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    /** The configured client with the circuit breaker switched off (threshold 0): this class tests the client. */
    private static ReferencePriceSource source(String url) {
        return new PriceServiceConfig().referencePriceSource(io.micrometer.observation.ObservationRegistry.NOOP,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), java.time.Clock.systemUTC(),
                url, Duration.ofSeconds(1), Duration.ofSeconds(3), 0, Duration.ofSeconds(30));
    }

    @Test
    void quotedLastIsReturned() throws IOException {
        String url = serve(exchange -> {
            assertEquals("/api/market-data/quotes/AAPL", exchange.getRequestURI().getPath());
            respond(exchange, 200, "{\"symbol\":\"AAPL\",\"last\":170.25,\"currency\":\"USD\",\"source\":\"END_OF_DAY\"}");
        });

        ReferencePrice price = source(url).lastPrice("AAPL");

        assertEquals(ReferencePrice.Reason.QUOTED, price.reason());
        assertEquals(Optional.of(new BigDecimal("170.25")), price.price());
    }

    @Test
    void notFoundIsNoQuote() throws IOException {
        String url = serve(answer(404, "{\"title\":\"Not Found\"}"));

        assertEquals(ReferencePrice.noQuote(), source(url).lastPrice("ZZZZ"));
    }

    @Test
    void lastNullOrNonPositiveIsNoQuote() throws IOException {
        String url = serve(exchange -> {
            String path = exchange.getRequestURI().getPath();
            String last = path.endsWith("NULL") ? "null" : path.endsWith("ZERO") ? "0" : "-1";
            respond(exchange, 200, "{\"symbol\":\"X\",\"last\":" + last + ",\"source\":\"END_OF_DAY\"}");
        });

        assertEquals(ReferencePrice.noQuote(), source(url).lastPrice("NULL"));
        assertEquals(ReferencePrice.noQuote(), source(url).lastPrice("ZERO"));
        assertEquals(ReferencePrice.noQuote(), source(url).lastPrice("NEG"));
    }

    @Test
    void serverErrorIsUnavailable() throws IOException {
        String url = serve(answer(503, "{}"));

        assertEquals(ReferencePrice.unavailable(), source(url).lastPrice("AAPL"));
    }

    @Test
    void unreadableBodyIsUnavailable() throws IOException {
        String url = serve(answer(200, "not json"));

        assertEquals(ReferencePrice.unavailable(), source(url).lastPrice("AAPL"));
    }

    @Test
    void unreachableIsUnavailable() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        assertEquals(ReferencePrice.unavailable(), source("http://127.0.0.1:" + closedPort).lastPrice("AAPL"));
    }

    @Test
    void slowAnswerTimesOutWithinFiveSeconds() throws IOException {
        String url = serve(exchange -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "{\"symbol\":\"AAPL\",\"last\":1,\"source\":\"END_OF_DAY\"}");
        });

        long started = System.nanoTime();
        ReferencePrice price = source(url).lastPrice("AAPL");
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

        assertEquals(ReferencePrice.unavailable(), price);
        assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, "answered after " + elapsed);
    }
}
