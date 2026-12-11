package org.example.streaming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** SPEC-0119 AC-4, AC-5: compose cannot switch Kafka off for this service, and the README says it needs Kafka. */
class KafkaRequiredDocsTest {

    @Test
    @SuppressWarnings("unchecked")
    void composeDoesNotPassTheHostSwitch() throws Exception {
        Path compose = Path.of("../docker-compose.yml");
        assumeTrue(Files.exists(compose), "the module is checked out without the repository root");

        Map<String, Object> root = new Yaml().load(Files.readString(compose));
        Map<String, Object> service = (Map<String, Object>) ((Map<String, Object>) root.get("services")).get("streaming-service");
        assertThat(service).as("compose service streaming-service").isNotNull();
        Map<String, Object> environment = (Map<String, Object>) service.getOrDefault("environment", Map.of());
        if (environment.containsKey("KAFKA_ENABLED")) {
            assertThat(String.valueOf(environment.get("KAFKA_ENABLED"))).isEqualTo("true");
        }
    }

    @Test
    void readmeSaysKafkaIsRequired() throws Exception {
        String readme = Files.readString(Path.of("README.md"));
        int start = readme.indexOf("\n## Configuration");
        assertThat(start).as("README has a Configuration section").isNotNegative();
        int end = readme.indexOf("\n## ", start + 1);
        String configuration = readme.substring(start, end < 0 ? readme.length() : end);

        assertThat(configuration).contains("KAFKA_ENABLED=false", "refuses to start", "no mock mode");
    }
}
