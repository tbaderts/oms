package org.example.oms.load;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * oms-core's timers as histograms from Mimir, the only place that has their buckets (SPEC-0168). The
 * services push every 15 s, so a reading is complete only once it holds exactly the observations the
 * service itself counts: {@link #awaitCounts} waits for that. Only the instance under test is read:
 * Mimir returns the series of an instance that has gone for another five minutes.
 */
final class MimirHistograms {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient http;
    private final String url;
    private String instance;

    /** @param url the base of Mimir's query API, {@code OMS_LOAD_MIMIR_URL} */
    MimirHistograms(HttpClient http, String url) {
        this.http = http;
        this.url = url;
    }

    /** The name a meter's series have in Mimir, without the {@code _bucket} suffix. */
    static String series(String meter) {
        return meter.replace('.', '_');
    }

    /** Fails when Mimir does not answer a query, naming the setting: called before any order is sent. */
    void requireReachable() {
        try {
            query("vector(1)");
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("The load suite reads its latencies from Mimir, which did not answer at"
                    + " OMS_LOAD_MIMIR_URL=" + url + ": " + e, e);
        }
    }

    /**
     * Finds the oms-core under test among those in Mimir by its start time, and reads only its series
     * from then on. Fails when Mimir has none, because then its metrics are not exported.
     *
     * @param startTime the instance's {@code process.start.time} as its actuator gives it: in
     *     milliseconds from the OTLP registry, in seconds from the in-memory one of a service without export
     */
    void awaitInstance(double startTime, Duration timeout, Duration poll) {
        long startMillis = Math.round(startTime < 1e11 ? startTime * 1000 : startTime);
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            String problem = "no such series";
            try {
                for (JsonNode sample : query("process_start_time{service_name=\"oms-core\"}")) {
                    double millis = Double.parseDouble(sample.path("value").get(1).asString());
                    if (Math.abs(millis - startMillis) < 10) {
                        instance = sample.path("metric").path("instance").asString();
                        return;
                    }
                }
            } catch (IOException | RuntimeException e) {
                problem = failedAttempt(e);
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Mimir at " + url + " has no metrics of the oms-core started at "
                        + java.time.Instant.ofEpochMilli(startMillis) + " (" + problem + "): does it run with OTLP_EXPORT_ENABLED=true?");
            }
            sleep(poll);
        }
    }

    /**
     * The timers' histograms once each holds exactly the observations the service counts. More of them
     * is as wrong as fewer: after a restart under the same name the old series stay for five minutes.
     *
     * @param liveCounts the observations by meter name, as the service counts them; read on every try
     */
    HistogramSnapshot awaitCounts(Supplier<Map<String, Long>> liveCounts, Duration timeout, Duration poll) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            String difference;
            try {
                Map<String, Long> counts = liveCounts.get();
                HistogramSnapshot snapshot = read(counts.keySet());
                difference = difference(snapshot, counts);
                if (difference.isEmpty()) {
                    return snapshot;
                }
            } catch (IOException | RuntimeException e) {
                difference = failedAttempt(e);
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Mimir at " + url + " does not agree with oms-core after "
                        + timeout.toSeconds() + " s: " + difference );
            }
            sleep(poll);
        }
    }

    private static String difference(HistogramSnapshot snapshot, Map<String, Long> counts) {
        StringBuilder difference = new StringBuilder();
        new TreeMap<>(counts).forEach((meter, expected) -> {
            long actual = snapshot.count(series(meter));
            if (actual != expected) {
                difference.append(difference.isEmpty() ? "" : ", ").append(series(meter)).append(" has ").append(actual)
                        .append(" observations, oms-core counts ").append(expected);
            }
        });
        return difference.toString();
    }

    private HistogramSnapshot read(Collection<String> meters) throws IOException {
        Map<String, TreeMap<Double, Double>> histograms = new HashMap<>();
        for (String meter : meters) {
            TreeMap<Double, Double> buckets = new TreeMap<>();
            for (JsonNode sample : query("sum by (le) (" + series(meter)
                    + "_bucket{service_name=\"oms-core\",instance=\"" + instance + "\"})")) {
                String le = sample.path("metric").path("le").asString();
                buckets.put("+Inf".equals(le) ? Double.POSITIVE_INFINITY : Double.parseDouble(le),
                        Double.parseDouble(sample.path("value").get(1).asString()));
            }
            histograms.put(series(meter), buckets);
        }
        return new HistogramSnapshot(histograms);
    }

    /** The result of one instant query. */
    private JsonNode query(String promql) throws IOException {
        URI uri = URI.create(url + "/api/v1/query?query=" + URLEncoder.encode(promql, StandardCharsets.UTF_8));
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("status " + response.statusCode() + " " + response.body());
            }
            return JSON.readTree(response.body()).path("data").path("result");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** A reading that failed is tried again until the deadline, unless this thread was interrupted. */
    private static String failedAttempt(Exception e) {
        if (Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException(e);
        }
        return e.toString();
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
