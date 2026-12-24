package org.example.oms.load;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.example.oms.service.OutboxRelay;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0142 AC-9: the recorded relay measurements are comparable, the relay is not slower than before
 * the change, and the default batch size is the fastest one measured. To change the default, measure
 * again with {@link OutboxRelayThroughputRunnerTest} and record the runs.
 */
class RelayThroughputRecordTest {

    private static final Path REPORTS =
            Path.of("../oms-knowledge-base/architecture/assessments/relay-throughput-2026-12-reports");

    @Test
    void theRateAfterIsNotLowerThanBefore() throws IOException {
        // The pair at size 100 was measured twice, in opposite order: the machine's speed drifts.
        JsonNode before = report("before-100.json");
        JsonNode beforeAgain = report("before-100-repeat.json");
        JsonNode afterAgain = report("after-100-repeat.json");
        List<JsonNode> after = List.of(report("after-100.json"), report("after-250.json"), report("after-500.json"));

        assertThat(List.of(before, beforeAgain, afterAgain, after.get(0), after.get(1), after.get(2))).allSatisfy(run -> {
            assertThat(run.get("rows").asInt()).isGreaterThanOrEqualTo(20_000);
            assertThat(run.get("fillsPerOrder").asInt()).isGreaterThanOrEqualTo(3);
            assertThat(run.get("host").asString()).isEqualTo(before.get("host").asString());
        });
        JsonNode best = after.stream().filter(run -> run.get("timedOutDrains").asInt() == 0)
                .max(Comparator.comparingInt(RelayThroughputRecordTest::rate)).orElseThrow();
        int fastestBefore = Math.max(rate(before), rate(beforeAgain));
        assertThat(rate(best)).isGreaterThanOrEqualTo(fastestBefore);
        assertThat(Math.min(rate(after.get(0)), rate(afterAgain))).as("at the same batch size")
                .isGreaterThanOrEqualTo(fastestBefore);

        int batchSize = best.get("batchSize").asInt();
        Matcher configured = Pattern.compile("batch-size: \\$\\{OUTBOX_BATCH_SIZE:(\\d+)}")
                .matcher(Files.readString(Path.of("src/main/resources/application.yml")));
        assertThat(configured.find()).as("application.yml has kafka.outbox.batch-size").isTrue();
        assertThat(configured.group(1)).as("default in application.yml").isEqualTo(String.valueOf(batchSize));
        assertThat(java.util.Arrays.stream(OutboxRelay.class.getConstructors())
                        .flatMap(constructor -> java.util.Arrays.stream(constructor.getParameters()))
                        .filter(parameter -> parameter.isAnnotationPresent(Value.class))
                        .map(parameter -> parameter.getAnnotation(Value.class).value()))
                .as("default in OutboxRelay").contains("${kafka.outbox.batch-size:" + batchSize + "}");
    }

    private static int rate(JsonNode run) {
        return run.get("messagesPerSecond").asInt();
    }

    private static JsonNode report(String name) throws IOException {
        return JsonMapper.shared().readTree(Files.readString(REPORTS.resolve(name)));
    }
}
