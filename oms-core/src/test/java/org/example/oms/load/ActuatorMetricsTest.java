package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** SPEC-0168 AC-6: the load suite reads counters and gauges live from {@code /actuator/metrics}. */
class ActuatorMetricsTest {

    private final StubHttp stub = StubHttp.start();
    private final ActuatorMetrics metrics = new ActuatorMetrics(HttpClient.newHttpClient(), stub.url(), () -> "Bearer ops");

    @AfterEach
    void stop() {
        stub.close();
    }

    @Test
    void readsACounterWithItsTagsAndTheToken() {
        stub.answer("/actuator/metrics/oms.commands.consumed?tag=outcome%3Aapplied", 200, meter("COUNT", "205.0"));

        assertEquals(205, metrics.count("oms.commands.consumed", Map.of("outcome", "applied")));
        assertEquals(List.of("Bearer ops"), stub.authorizations());
    }

    @Test
    void readsATimersCountAndNotItsTotal() {
        stub.answer("/actuator/metrics/oms.outbox.publish", 200, """
                {"name":"oms.outbox.publish","baseUnit":"milliseconds","measurements":[
                {"statistic":"COUNT","value":67.0},{"statistic":"TOTAL_TIME","value":99.0},{"statistic":"MAX","value":3.0}]}""");

        assertEquals(67, metrics.count("oms.outbox.publish", Map.of()));
    }

    @Test
    void readsAGauge() {
        stub.answer("/actuator/metrics/oms.outbox.oldest.age", 200, meter("VALUE", "1.25"));

        assertEquals(1.25, metrics.gauge("oms.outbox.oldest.age"));
    }

    /** Micrometer writes a gauge without a value as the text "NaN". */
    @Test
    void aGaugeWithoutAValueIsNotANumber() {
        stub.answer("/actuator/metrics/oms.outbox.oldest.age", 200, meter("VALUE", "\"NaN\""));

        assertEquals(Double.NaN, metrics.gauge("oms.outbox.oldest.age"));
    }

    @Test
    void aTagValueNotCountedYetIsZeroWhenTheMeterExists() {
        stub.answer("/actuator/metrics/oms.commands.consumed", 200, meter("COUNT", "3.0"));

        assertEquals(0, metrics.count("oms.commands.consumed", Map.of("outcome", "applied")));
    }

    @Test
    void anUnknownMeterIsAnErrorUnlessItMayBeMissing() {
        assertEquals(0, metrics.countOrZero("oms.commands.consumed", Map.of()));
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> metrics.count("oms.commands.consumed", Map.of()));
        assertTrue(error.getMessage().contains("oms.commands.consumed"), error.getMessage());
        assertThrows(IllegalStateException.class, () -> metrics.gauge("oms.outbox.pending"));
    }

    @Test
    void tellsWhetherAMeterIsRegistered() {
        stub.answer("/actuator/metrics/oms.order.time_to_ack", 200, meter("COUNT", "0.0"));

        assertTrue(metrics.has("oms.order.time_to_ack"));
        assertFalse(metrics.has("oms.order.time_to_market"));
    }

    @Test
    void aRefusedRequestIsAlwaysAnError() {
        stub.answer("/actuator/metrics/oms.commands.consumed", 403, "{}");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> metrics.countOrZero("oms.commands.consumed", Map.of()));
        assertTrue(error.getMessage().contains("403"), error.getMessage());
    }

    private static String meter(String statistic, String value) {
        return "{\"name\":\"m\",\"measurements\":[{\"statistic\":\"" + statistic + "\",\"value\":" + value + "}],\"availableTags\":[]}";
    }
}
