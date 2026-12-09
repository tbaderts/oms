package org.example.oms.profile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** SPEC-0116 AC-2: the Tempo client finds every trace of a window and fetches each one. */
class TempoClientTest {

    private static final String QUERY = "{ name = \"http post /api/command/execute\" } >> { name = \"pipeline OrderCreationPipeline\" }";

    /** Stub traces: id {@code t<second>} started at that epoch second, for seconds 1000..1029. */
    private static final int FIRST = 1000;
    private static final int COUNT = 30;

    private HttpServer server;
    private final List<Map<String, String>> searches = Collections.synchronizedList(new ArrayList<>());
    private final List<String> authorizations = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/search", this::search);
        server.createContext("/api/v2/traces/", exchange -> {
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            String id = exchange.getRequestURI().getPath().substring("/api/v2/traces/".length());
            if (id.equals("missing")) {
                respond(exchange, 404, "trace not found");
            } else {
                respond(exchange, 200, "{\"trace\":{\"id\":\"" + id + "\"}}");
            }
        });
        server.start();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    private void search(HttpExchange exchange) throws IOException {
        authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : exchange.getRequestURI().getRawQuery().split("&")) {
            String[] kv = pair.split("=", 2);
            params.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        searches.add(params);
        long start = Long.parseLong(params.get("start"));
        long end = Long.parseLong(params.get("end"));
        int limit = Integer.parseInt(params.get("limit"));
        StringBuilder body = new StringBuilder("{\"traces\":[");
        int found = 0;
        for (int second = FIRST; second < FIRST + COUNT && found < limit; second++) {
            if (second >= start && second <= end) {
                body.append(found++ == 0 ? "" : ",").append("{\"traceID\":\"t").append(second).append("\"}");
            }
        }
        respond(exchange, 200, body.append("]}").toString());
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void splitsWindowWhenSearchHitsLimit() {
        TempoClient client = new TempoClient(baseUrl(), null);

        List<String> ids = client.search(QUERY, Instant.ofEpochSecond(FIRST - 2), Instant.ofEpochSecond(FIRST + COUNT + 10), 10);

        assertEquals(COUNT, ids.size(), "every trace of the window");
        assertEquals(COUNT, new HashSet<>(ids).size(), "no duplicates where halves share a second");
        assertTrue(searches.size() > 1, "the full window hit the limit, so it was split");
        Map<String, String> first = searches.getFirst();
        assertEquals(QUERY, first.get("q"));
        assertEquals(String.valueOf(FIRST - 2), first.get("start"));
        assertEquals(String.valueOf(FIRST + COUNT + 10), first.get("end"));
        assertTrue(searches.stream().allMatch(s -> Long.parseLong(s.get("end")) - Long.parseLong(s.get("start")) >= 0));
    }

    @Test
    void refusesWhenOneSecondStillHitsTheLimit() {
        TempoClient client = new TempoClient(baseUrl(), null);

        assertThrows(IllegalStateException.class,
                () -> client.search(QUERY, Instant.ofEpochSecond(FIRST), Instant.ofEpochSecond(FIRST + COUNT), 1));
    }

    @Test
    void sendsTheAuthHeaderOnlyWhenGiven() {
        new TempoClient(baseUrl(), "Basic YWRtaW46c2VjcmV0").search(QUERY, Instant.ofEpochSecond(FIRST), Instant.ofEpochSecond(FIRST + 1), 10);
        new TempoClient(baseUrl(), null).trace("t1000");

        assertEquals("Basic YWRtaW46c2VjcmV0", authorizations.get(0));
        assertNull(authorizations.get(1));
    }

    @Test
    void fetchesATraceAndFailsOnAMissingOne() {
        TempoClient client = new TempoClient(baseUrl() + "/", null);

        assertEquals("{\"trace\":{\"id\":\"t1003\"}}", client.trace("t1003"));
        IllegalStateException missing = assertThrows(IllegalStateException.class, () -> client.trace("missing"));
        assertTrue(missing.getMessage().contains("404"), missing.getMessage());
    }

    @Test
    void readsUrlAndAuthFromTheEnvironment() {
        TempoClient defaults = TempoClient.fromEnvironment(Map.of());
        TempoClient proxy = TempoClient.fromEnvironment(Map.of(
                "OMS_PROFILE_TEMPO_URL", "http://localhost:3000/api/datasources/proxy/uid/oms-tempo",
                "OMS_PROFILE_TEMPO_AUTH", "Basic x"));

        assertEquals("http://localhost:3200", defaults.baseUrl());
        assertNull(defaults.authorization());
        assertEquals("http://localhost:3000/api/datasources/proxy/uid/oms-tempo", proxy.baseUrl());
        assertEquals("Basic x", proxy.authorization());
    }
}
