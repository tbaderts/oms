package org.omslab.core.service.instrument;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.omslab.common.model.marketdata.InstrumentListing;
import org.omslab.core.config.PriceServiceConfig;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import io.micrometer.observation.ObservationRegistry;

/** SPEC-0182 AC-6: only a complete listing is a listing; a 404 is "none yet", all else "unavailable". */
class InstrumentListingClientTest {

    private HttpServer server;
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stop() {
        release.countDown();
        if (server != null) {
            server.stop(0);
        }
    }

    private InstrumentListingClient serving(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/api/market-data/instruments/listing", handler);
        server.start();
        return client(server.getAddress().getPort());
    }

    private InstrumentListingClient answering(int status, String body) throws IOException {
        return serving(exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    private static InstrumentListingClient client(int port) {
        return new PriceServiceConfig().instrumentListingClient(ObservationRegistry.NOOP,
                "http://127.0.0.1:" + port, Duration.ofSeconds(1), Duration.ofMillis(500));
    }

    @Test
    void readsTheListing() throws IOException {
        InstrumentListing listing = answering(200, """
                {"downloadedAt":"2026-12-28T06:00:00Z",
                 "instruments":[{"symbol":"F","name":"Ford Motor Company","type":"Stock"},{"symbol":"NEWCO"}]}""")
                .fetch().orElseThrow();

        assertEquals(Instant.parse("2026-12-28T06:00:00Z"), listing.getDownloadedAt().toInstant());
        assertEquals(2, listing.getInstruments().size());
        assertEquals("Ford Motor Company", listing.getInstruments().get(0).getName());
    }

    @Test
    void notFoundIsNoListing() throws IOException {
        assertTrue(answering(404, "{\"title\":\"Not Found\"}").fetch().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 500, 503})
    void errorStatusIsUnavailable(int status) throws IOException {
        InstrumentListingClient client = answering(status, "{}");
        assertThrows(InstrumentListingUnavailableException.class, client::fetch);
    }

    /** Cut off, not JSON, without the time, without the instruments, empty. */
    @ParameterizedTest
    @ValueSource(strings = {
        "{\"downloadedAt\":\"2026-12-28T06:00:00Z\",\"instruments\":[{\"symbol\":\"F\"},",
        "<html>",
        "{\"instruments\":[{\"symbol\":\"F\"}]}",
        "{\"downloadedAt\":\"2026-12-28T06:00:00Z\",\"instruments\":null}",
        ""})
    void incompleteAnswerIsUnavailable(String body) throws IOException {
        InstrumentListingClient client = answering(200, body);
        assertThrows(InstrumentListingUnavailableException.class, client::fetch);
    }

    @Test
    void slowAnswerIsUnavailable() throws IOException {
        InstrumentListingClient client = serving(exchange -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        assertThrows(InstrumentListingUnavailableException.class, client::fetch);
    }

    @Test
    void noConnectionIsUnavailable() throws IOException {
        int port;
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }
        assertThrows(InstrumentListingUnavailableException.class, client(port)::fetch);
    }
}
