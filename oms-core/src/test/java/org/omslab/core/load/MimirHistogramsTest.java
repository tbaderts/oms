package org.omslab.core.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** SPEC-0168 AC-6, AC-7: the load suite reads its latency histograms from Mimir, or does not start. */
class MimirHistogramsTest {

    private static final String TIMER = "oms.order.time_to_ack";
    private static final String BUCKETS = "sum by (le) (oms_order_time_to_ack_bucket{service_name=\"oms-core\",instance=\"core-1\"})";
    private static final String INSTANCES = "process_start_time{service_name=\"oms-core\"}";
    private static final Duration POLL = Duration.ofMillis(20);

    private final StubHttp stub = StubHttp.start();
    private final MimirHistograms mimir = new MimirHistograms(HttpClient.newHttpClient(), stub.url() + "/prometheus");

    @BeforeEach
    void findTheInstance() {
        answer(INSTANCES, instances(Map.of("core-0", "1798300000000", "core-1", "1798310980809")));
        mimir.awaitInstance(1798310980.809, Duration.ofSeconds(5), POLL);
    }

    @AfterEach
    void stop() {
        stub.close();
    }

    @Test
    void readsTheBucketsOfATimerInMilliseconds() {
        answer(BUCKETS, vector(Map.of("1.0", 10, "5.0", 60, "+Inf", 110)));

        HistogramSnapshot snapshot = mimir.awaitCounts(() -> Map.of(TIMER, 110L), Duration.ofSeconds(5), POLL);

        assertEquals(Map.of(1.0, 10.0, 5.0, 60.0, Double.POSITIVE_INFINITY, 110.0), snapshot.buckets("oms_order_time_to_ack"));
    }

    @Test
    void theStartTimeMayBeInMilliseconds() {
        answer(BUCKETS, vector(Map.of("1.0", 10, "+Inf", 110)));
        mimir.awaitInstance(1.798310980809E12, Duration.ofSeconds(5), POLL);

        assertEquals(110, mimir.awaitCounts(() -> Map.of(TIMER, 110L), Duration.ofSeconds(5), POLL).count("oms_order_time_to_ack"));
    }

    @Test
    void anInstanceThatExportsNothingStopsTheRun() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> mimir.awaitInstance(1798320000.5, Duration.ofMillis(100), POLL));
        assertTrue(error.getMessage().contains("OTLP_EXPORT_ENABLED"), error.getMessage());
    }

    @Test
    void waitsForThePushThatHoldsEveryObservation() {
        answer(BUCKETS, vector(Map.of("1.0", 10, "+Inf", 90)));
        try (var later = Executors.newSingleThreadScheduledExecutor()) {
            later.schedule(() -> answer(BUCKETS, vector(Map.of("1.0", 10, "+Inf", 110))), 200, TimeUnit.MILLISECONDS);

            assertEquals(110, mimir.awaitCounts(() -> Map.of(TIMER, 110L), Duration.ofSeconds(10), POLL).count("oms_order_time_to_ack"));
        }
    }

    @Test
    void aTimerThatHasRecordedNothingNeedsNoSeries() {
        answer(BUCKETS, vector(Map.of()));

        assertEquals(0, mimir.awaitCounts(() -> Map.of(TIMER, 0L), Duration.ofSeconds(5), POLL).count("oms_order_time_to_ack"));
    }

    @Test
    void missingObservationsFailWithBothNumbers() {
        answer(BUCKETS, vector(Map.of("1.0", 10, "+Inf", 90)));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> mimir.awaitCounts(() -> Map.of(TIMER, 110L), Duration.ofMillis(100), POLL));
        assertTrue(error.getMessage().contains("oms_order_time_to_ack") && error.getMessage().contains("90")
                && error.getMessage().contains("110"), error.getMessage());
    }

    @Test
    void leftoversOfAnEarlierInstanceAreNotTakenForThisRun() {
        answer(BUCKETS, vector(Map.of("1.0", 10, "+Inf", 200)));

        assertThrows(IllegalStateException.class, () -> mimir.awaitCounts(() -> Map.of(TIMER, 110L), Duration.ofMillis(100), POLL));
    }

    @Test
    void observationsRecordedWhileWaitingAreExpectedToo() {
        answer(BUCKETS, vector(Map.of("1.0", 10, "+Inf", 111)));
        AtomicLong live = new AtomicLong(110);

        assertEquals(111, mimir.awaitCounts(() -> Map.of(TIMER, live.getAndSet(111)), Duration.ofSeconds(10), POLL)
                .count("oms_order_time_to_ack"));
    }

    @Test
    void aReadingThatFailsOnceIsTriedAgain() {
        answer(BUCKETS, "<html>starting</html>");
        AtomicLong reads = new AtomicLong();

        HistogramSnapshot snapshot = mimir.awaitCounts(() -> {
            if (reads.incrementAndGet() == 1) {
                throw new IllegalStateException("oms-core answered 503");
            }
            if (reads.get() == 3) {
                answer(BUCKETS, vector(Map.of("1.0", 10, "+Inf", 110)));
            }
            return Map.of(TIMER, 110L);
        }, Duration.ofSeconds(10), POLL);

        assertEquals(110, snapshot.count("oms_order_time_to_ack"));
    }

    @Test
    void aReachableMimirPassesTheCheck() {
        answer("vector(1)", vector(Map.of()));

        mimir.requireReachable();
    }

    @Test
    void unreachableMimirStopsTheRunNamingTheUrl() {
        String url = stub.url() + "/prometheus";
        stub.close();

        IllegalStateException error = assertThrows(IllegalStateException.class, mimir::requireReachable);
        assertTrue(error.getMessage().contains("OMS_LOAD_MIMIR_URL") && error.getMessage().contains(url), error.getMessage());
    }

    @Test
    void aMimirThatAnswersAnErrorStopsTheRunToo() {
        IllegalStateException error = assertThrows(IllegalStateException.class, mimir::requireReachable);
        assertTrue(error.getMessage().contains("OMS_LOAD_MIMIR_URL") && error.getMessage().contains("404"), error.getMessage());
    }

    @Test
    void anUnusableUrlOrAnswerNamesTheSettingToo() {
        MimirHistograms withoutScheme = new MimirHistograms(HttpClient.newHttpClient(), "localhost:9009/prometheus");
        assertTrue(assertThrows(IllegalStateException.class, withoutScheme::requireReachable).getMessage().contains("OMS_LOAD_MIMIR_URL"));

        answer("vector(1)", "<html>a login page</html>");
        assertTrue(assertThrows(IllegalStateException.class, mimir::requireReachable).getMessage().contains("OMS_LOAD_MIMIR_URL"));
    }

    private void answer(String query, String body) {
        stub.answer("/prometheus/api/v1/query?query=" + URLEncoder.encode(query, StandardCharsets.UTF_8), 200, body);
    }

    private static String instances(Map<String, String> startTimes) {
        StringBuilder result = new StringBuilder();
        startTimes.forEach((instance, millis) -> result.append(result.isEmpty() ? "" : ",")
                .append("{\"metric\":{\"instance\":\"" + instance + "\"},\"value\":[1798311000.1,\"" + millis + "\"]}"));
        return "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[" + result + "]}}";
    }

    private static String vector(Map<String, Integer> buckets) {
        StringBuilder result = new StringBuilder();
        buckets.forEach((le, count) -> result.append(result.isEmpty() ? "" : ",")
                .append("{\"metric\":{\"le\":\"" + le + "\"},\"value\":[1798300000.1,\"" + count + "\"]}"));
        return "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[" + result + "]}}";
    }
}
