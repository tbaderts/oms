package org.example.simulator.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** SPEC-0124 AC-9: invalid fill-model settings stop the simulator at startup, naming the setting. */
class SimulatorPropertiesTest {

    @Test
    void randomFillDefaults() {
        SimulatorProperties properties = bind(Map.of());

        assertEquals(FillModel.FIXED, properties.fillModel());
        SimulatorProperties.RandomFills random = properties.randomFills();
        assertEquals(6, random.maxFills());
        assertEquals(100, random.roundLot());
        assertEquals(Duration.ofMillis(50), random.minDelay());
        assertEquals(Duration.ofMillis(500), random.maxDelay());
        assertEquals(2, random.priceTicks());
        assertNull(random.seed());
    }

    @Test
    void bindsTheRandomModelAndItsSettings() {
        SimulatorProperties properties = bind(Map.of(
                "simulator.fill-model", "random",
                "simulator.random-fills.max-fills", "3",
                "simulator.random-fills.round-lot", "10",
                "simulator.random-fills.min-delay", "5ms",
                "simulator.random-fills.max-delay", "5ms",
                "simulator.random-fills.price-ticks", "0",
                "simulator.random-fills.seed", "42"));

        assertEquals(FillModel.RANDOM, properties.fillModel());
        assertEquals(new SimulatorProperties.RandomFills(3, 10, Duration.ofMillis(5), Duration.ofMillis(5), 0, 42L),
                properties.randomFills());
    }

    @Test
    void anEmptySeedMeansUnseeded() {
        assertNull(bind(Map.of("simulator.random-fills.seed", "")).randomFills().seed());
    }

    @Test
    void rejectsInvalidRandomFillSettings() {
        assertInvalid("simulator.random-fills.max-fills", () -> random(0, 100, 50, 500, 2));
        assertInvalid("simulator.random-fills.round-lot", () -> random(6, 0, 50, 500, 2));
        assertInvalid("simulator.random-fills.min-delay", () -> random(6, 100, -1, 500, 2));
        assertInvalid("simulator.random-fills.max-delay", () -> random(6, 100, 600, 500, 2));
        assertInvalid("simulator.random-fills.price-ticks", () -> random(6, 100, 50, 500, -1));
    }

    @Test
    void rejectsInvalidRandomFillSettingsAtBinding() {
        BindException e = assertThrows(BindException.class, () -> bind(Map.of("simulator.random-fills.max-fills", "0")));
        assertTrue(rootMessage(e).contains("simulator.random-fills.max-fills"), rootMessage(e));
    }

    @Test
    void rejectsUnknownFillModel() {
        BindException e = assertThrows(BindException.class, () -> bind(Map.of("simulator.fill-model", "banana")));
        assertTrue(e.getMessage().contains("simulator.fill-model"), e.getMessage());
    }

    private static void random(int maxFills, int roundLot, long minMillis, long maxMillis, int ticks) {
        new SimulatorProperties.RandomFills(
                maxFills, roundLot, Duration.ofMillis(minMillis), Duration.ofMillis(maxMillis), ticks, null);
    }

    private static void assertInvalid(String setting, Runnable construction) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, construction::run);
        assertTrue(e.getMessage().startsWith(setting), e.getMessage());
    }

    private static SimulatorProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values))
                .bindOrCreate("simulator", SimulatorProperties.class);
    }

    private static String rootMessage(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause.getMessage();
    }
}
