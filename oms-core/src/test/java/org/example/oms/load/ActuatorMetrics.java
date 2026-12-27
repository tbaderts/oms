package org.example.oms.load;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Single counters and gauges of one service, read live from {@code /actuator/metrics/{name}}
 * (SPEC-0168). The endpoint has no histogram buckets: percentiles come from {@link MimirHistograms}.
 */
final class ActuatorMetrics {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http;
    private final String baseUrl;
    private final Supplier<String> authorization;

    /** @param authorization the {@code Authorization} header of each request, or null for an open actuator */
    ActuatorMetrics(HttpClient http, String baseUrl, Supplier<String> authorization) {
        this.http = http;
        this.baseUrl = baseUrl;
        this.authorization = authorization;
    }

    /**
     * How often a counter or timer has recorded with these tags. Zero when the meter exists without
     * them; an error when there is no such meter, so that a renamed meter never reads as zero.
     */
    long count(String name, Map<String, String> tags) {
        OptionalDouble count = read(name, "COUNT", tags);
        if (count.isEmpty() && (tags.isEmpty() || read(name, "COUNT", Map.of()).isEmpty())) {
            throw noMeter(name);
        }
        return Math.round(count.orElse(0));
    }

    /** As {@link #count}, but zero when the meter does not exist: it may only register on first use. */
    long countOrZero(String name, Map<String, String> tags) {
        return Math.round(read(name, "COUNT", tags).orElse(0));
    }

    /** Whether the service has registered the meter. */
    boolean has(String name) {
        return read(name, null, Map.of()).isPresent();
    }

    /** A gauge's current value; an error when there is no such gauge. */
    double gauge(String name) {
        return read(name, "VALUE", Map.of()).orElseThrow(() -> noMeter(name));
    }

    private IllegalStateException noMeter(String name) {
        return new IllegalStateException("no meter " + name + " at " + baseUrl + "/actuator/metrics");
    }

    /** One statistic (null for the first) summed over the meters with these tags; empty when there are none (404). */
    private OptionalDouble read(String name, String statistic, Map<String, String> tags) {
        String query = new TreeMap<>(tags).entrySet().stream()
                .map(t -> "tag=" + URLEncoder.encode(t.getKey() + ":" + t.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        URI uri = URI.create(baseUrl + "/actuator/metrics/" + name + (query.isEmpty() ? "" : "?" + query));
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).GET();
        if (authorization != null) {
            request.header("Authorization", authorization.get());
        }
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                return OptionalDouble.empty();
            }
            if (response.statusCode() != 200) {
                throw new IllegalStateException(uri + " answered " + response.statusCode());
            }
            for (JsonNode measurement : JSON.readTree(response.body()).path("measurements")) {
                if (statistic == null || statistic.equals(measurement.path("statistic").asString())) {
                    // A gauge without a value is the text "NaN", which asDouble() refuses.
                    return OptionalDouble.of(Double.parseDouble(measurement.path("value").asString()));
                }
            }
            throw new IllegalStateException(uri + " has no statistic " + statistic);
        } catch (IOException e) {
            throw new UncheckedIOException(uri + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
