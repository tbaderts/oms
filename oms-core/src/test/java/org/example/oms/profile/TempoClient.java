package org.example.oms.profile;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads traces from Tempo's HTTP API (SPEC-0116 design D1): {@code /api/search} for the trace ids of
 * a TraceQL query over a window, and {@code /api/v2/traces/{id}} for one trace as OTLP JSON.
 *
 * <p>The base URL is {@code OMS_PROFILE_TEMPO_URL}, by default {@value #DEFAULT_URL}; through
 * Grafana's datasource proxy it is {@code http://localhost:3000/api/datasources/proxy/uid/oms-tempo},
 * with {@code OMS_PROFILE_TEMPO_AUTH} as the {@code Authorization} header value.
 */
public final class TempoClient {

    public static final String DEFAULT_URL = "http://localhost:3200";
    public static final String URL_VARIABLE = "OMS_PROFILE_TEMPO_URL";
    public static final String AUTH_VARIABLE = "OMS_PROFILE_TEMPO_AUTH";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final String baseUrl;
    private final String authorization;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    /** A client for the base URL; authorization is the header value, or null for none. */
    public TempoClient(String baseUrl, String authorization) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.authorization = authorization == null || authorization.isBlank() ? null : authorization;
    }

    /** A client configured from {@value #URL_VARIABLE} and {@value #AUTH_VARIABLE}. */
    public static TempoClient fromEnvironment(Map<String, String> environment) {
        String url = environment.get(URL_VARIABLE);
        return new TempoClient(url == null || url.isBlank() ? DEFAULT_URL : url, environment.get(AUTH_VARIABLE));
    }

    public String baseUrl() {
        return baseUrl;
    }

    public String authorization() {
        return authorization;
    }

    /**
     * The ids of the traces the query matches over [start, end], each once. Tempo answers at most
     * {@code limit} ids per search, so a search that returns that many is split into two halves until
     * every window returns fewer. Throws when a window of one second still returns the limit.
     */
    public List<String> search(String traceQl, Instant start, Instant end, int limit) {
        Set<String> ids = new LinkedHashSet<>();
        search(traceQl, start.getEpochSecond(), end.getEpochSecond(), limit, ids);
        return new ArrayList<>(ids);
    }

    private void search(String traceQl, long start, long end, int limit, Set<String> ids) {
        String url = baseUrl + "/api/search?q=" + URLEncoder.encode(traceQl, StandardCharsets.UTF_8)
                + "&start=" + start + "&end=" + end + "&limit=" + limit;
        List<String> found = new ArrayList<>();
        for (JsonNode trace : JSON.readTree(get(url)).path("traces")) {
            found.add(trace.path("traceID").asString());
        }
        if (found.size() < limit) {
            ids.addAll(found);
            return;
        }
        if (end - start <= 1) {
            throw new IllegalStateException("Tempo returned the limit of " + limit + " traces for the window "
                    + start + ".." + end + " s; raise the limit");
        }
        long middle = start + (end - start) / 2;
        search(traceQl, start, middle, limit, ids);
        search(traceQl, middle, end, limit, ids);
    }

    /** One trace as Tempo's OTLP JSON. */
    public String trace(String id) {
        return get(baseUrl + "/api/v2/traces/" + URLEncoder.encode(id, StandardCharsets.UTF_8));
    }

    private String get(String url) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Tempo answered " + response.statusCode() + " for " + url);
            }
            return response.body();
        } catch (IOException e) {
            throw new IllegalStateException("Could not reach Tempo at " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted reading " + url, e);
        }
    }
}
