package org.example.streaming.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import com.sun.net.httpserver.HttpServer;

import reactor.core.publisher.Flux;

/** SPEC-0097 AC-6: the streaming service's client-credentials token, fetched once and cached until near expiry. */
class ClientCredentialsTokenProviderTest {

    private final AtomicInteger requests = new AtomicInteger();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private volatile long expiresIn = 300;
    private volatile int status = 200;
    private HttpServer server;

    private ClientCredentialsTokenProvider provider() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/token", exchange -> {
            int n = requests.incrementAndGet();
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = ("{\"access_token\":\"token-" + n + "\",\"expires_in\":" + expiresIn + ",\"token_type\":\"Bearer\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        String uri = "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
        return new ClientCredentialsTokenProvider(WebClient.builder().build(), uri, "oms-streaming-service", "s3cr:t");
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void fetchesOnceAndCachesUntilExpiry() throws IOException {
        ClientCredentialsTokenProvider provider = provider();
        List<String> tokens = Flux.range(0, 20).flatMap(i -> provider.token()).collectList().block();
        assertEquals(20, tokens.size());
        tokens.forEach(token -> assertEquals("token-1", token));
        assertEquals("token-1", provider.token().block());
        assertEquals(1, requests.get(), "concurrent and later callers share one fetch");

        provider.invalidate();
        assertEquals("token-2", provider.token().block(), "a dropped token is fetched again");
    }

    @Test
    void refetchesAfterExpiry() throws IOException {
        expiresIn = ClientCredentialsTokenProvider.MARGIN_SECONDS; // expires within the margin: never reused
        ClientCredentialsTokenProvider provider = provider();
        assertEquals("token-1", provider.token().block());
        assertEquals("token-2", provider.token().block());
        assertEquals(2, requests.get());
    }

    @Test
    void sendsBasicClientAuthentication() throws IOException {
        ClientCredentialsTokenProvider provider = provider();
        provider.token().block();
        assertEquals("Basic " + Base64.getEncoder().encodeToString("oms-streaming-service:s3cr:t".getBytes(StandardCharsets.UTF_8)),
                authorizations.getFirst());
        assertEquals("grant_type=client_credentials", bodies.getFirst());
    }

    @Test
    void aFailedFetchIsNotCached() throws IOException {
        status = 401;
        ClientCredentialsTokenProvider provider = provider();
        assertThrows(RuntimeException.class, () -> provider.token().block());
        status = 200;
        assertEquals("token-2", provider.token().block());
    }
}
