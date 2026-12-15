package org.example.simulator.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.yaml.snakeyaml.Yaml;

/**
 * SPEC-0124 AC-10: the application keeps the fixed fill model unless told otherwise, and the local
 * compose stack runs the random one.
 */
class FillModelConfigTest {

    @Test
    void applicationDefaultsToFixed() throws IOException {
        SimulatorProperties properties = bind(Map.of());

        assertEquals(FillModel.FIXED, properties.fillModel());
        assertEquals(new SimulatorProperties.RandomFills(6, 100, java.time.Duration.ofMillis(50),
                java.time.Duration.ofMillis(500), 2, null), properties.randomFills());
    }

    @Test
    void environmentVariablesSelectAndTuneTheRandomModel() throws IOException {
        SimulatorProperties properties = bind(Map.of(
                "SIMULATOR_FILL_MODEL", "random",
                "SIMULATOR_MAX_FILLS", "4",
                "SIMULATOR_ROUND_LOT", "10",
                "SIMULATOR_FILL_DELAY_MIN", "20ms",
                "SIMULATOR_FILL_DELAY_MAX", "80ms",
                "SIMULATOR_PRICE_TICKS", "1",
                "SIMULATOR_FILL_SEED", "7"));

        assertEquals(FillModel.RANDOM, properties.fillModel());
        assertEquals(new SimulatorProperties.RandomFills(4, 10, java.time.Duration.ofMillis(20),
                java.time.Duration.ofMillis(80), 1, 7L), properties.randomFills());
    }

    @Test
    @SuppressWarnings("unchecked")
    void composeDefaultsTheSimulatorToRandom() throws IOException {
        Map<String, Object> compose;
        try (Reader reader = Files.newBufferedReader(Path.of("../docker-compose.yml"))) {
            compose = new Yaml().load(reader);
        }
        Map<String, Object> simulator = (Map<String, Object>) ((Map<String, Object>) compose.get("services")).get("exchange-simulator");
        Map<String, Object> environment = (Map<String, Object>) simulator.get("environment");

        assertEquals("${SIMULATOR_FILL_MODEL:-random}", environment.get("SIMULATOR_FILL_MODEL"));
    }

    private static SimulatorProperties bind(Map<String, Object> variables) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new MapPropertySource("variables", variables));
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(source -> environment.getPropertySources().addLast(source));
        return Binder.get(environment).bindOrCreate("simulator", SimulatorProperties.class);
    }
}
