package org.example.simulator.kafka.errors;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * SPEC-0077 AC-10: this service's application.yml names the service and uses the shared
 * kafka.error-policy.* defaults. The policy itself is tested in oms-kafka-errors (SPEC-0107).
 */
class ErrorPolicyYamlTest {

    @Test
    void theServiceYamlNamesItselfAndUsesTheSharedDefaults() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/application.yml")) {
            Map<String, Object> yaml = new Yaml().load(in);
            @SuppressWarnings("unchecked")
            Map<String, Object> policy = (Map<String, Object>) ((Map<String, Object>) yaml.get("kafka")).get("error-policy");
            assertThat(policy).containsEntry("service-name", "oms-exchange-simulator")
                    .containsEntry("retry-for", "${KAFKA_RETRY_FOR:PT2M}")
                    .containsEntry("initial-interval", "${KAFKA_RETRY_INITIAL:PT0.5S}")
                    .containsEntry("max-interval", "${KAFKA_RETRY_MAX:PT30S}")
                    .containsEntry("multiplier", 2.0);
        }
    }
}
