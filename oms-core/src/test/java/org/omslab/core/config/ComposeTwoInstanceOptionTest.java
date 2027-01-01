package org.omslab.core.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * SPEC-0144 AC-4: the compose stack can run a second oms-core on port 8095, and does so only when the
 * profile {@code two-instances} is named. On a running stack,
 * {@code scripts/two-instance-smoke-test.mjs} checks that both instances work.
 */
class ComposeTwoInstanceOptionTest {

    private static final String SECOND = "oms-core-2";

    @Test
    void theSecondInstanceIsBehindAProfile() throws IOException {
        Map<String, Map<String, Object>> services = services();
        Map<String, Object> first = services.get("oms-core");
        Map<String, Object> second = services.get(SECOND);

        assertThat(second).as("the service " + SECOND).isNotNull();
        assertThat(second.get("profiles")).isEqualTo(List.of("two-instances"));
        assertThat(second.get("container_name")).isEqualTo(SECOND);
        assertThat(second.get("ports")).isEqualTo(List.of("127.0.0.1:8095:8090"));
        assertThat(second.get("depends_on")).as("the first migrates the databases before the second connects")
                .isEqualTo(Map.of("oms-core", Map.of("condition", "service_healthy")));
        assertThat(second.get("image")).isEqualTo(first.get("image"));
        assertThat(second.get("environment")).as("configured as the first").isEqualTo(first.get("environment"));

        assertThat(first).doesNotContainKey("profiles");
        services.forEach((name, service) -> assertThat(dependencies(service)).as("dependencies of " + name).doesNotContain(SECOND));
    }

    @Test
    void jvmOptionsAreEmptyUnlessSet() throws IOException {
        assertThat((Map<?, ?>) services().get("oms-core").get("environment"))
                .extracting(environment -> environment.get("JAVA_TOOL_OPTIONS")).isEqualTo("${OMS_CORE_JAVA_TOOL_OPTIONS:-}");
    }

    private static Iterable<String> dependencies(Map<String, Object> service) {
        return switch (service.get("depends_on")) {
            case null -> List.of();
            case List<?> names -> names.stream().map(String::valueOf).toList();
            case Map<?, ?> conditions -> conditions.keySet().stream().map(String::valueOf).toList();
            default -> throw new AssertionError("depends_on is neither a list nor a map");
        };
    }

    private static Map<String, Map<String, Object>> services() throws IOException {
        try (Reader reader = Files.newBufferedReader(Path.of("../docker-compose.yml"))) {
            Map<String, Map<String, Map<String, Object>>> compose = new Yaml().load(reader);
            return compose.get("services");
        }
    }
}
