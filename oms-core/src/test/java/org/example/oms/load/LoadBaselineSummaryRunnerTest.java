package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Summarises the three measured runs of one order count (SPEC-0101 AC-2, AC-5, AC-6).
 *
 * <p>Runs only with {@code OMS_LOAD_SUMMARY} set to the comma-separated paths of the measured runs'
 * {@code .json} reports. It writes {@code baseline-summary-<orders>-<timestamp>.md} and {@code .json}
 * into {@code OMS_LOAD_REPORT_DIR} ({@code build/load-reports} by default). It fails, writing
 * nothing, when the runs are not exactly three valid measured runs of one order count. The logic is
 * {@link BaselineSummary}, unit-tested in {@code BaselineSummaryTest}.
 */
@EnabledIfEnvironmentVariable(named = "OMS_LOAD_SUMMARY", matches = ".+")
class LoadBaselineSummaryRunnerTest {

    private static final DateTimeFormatter FILE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    @Test
    void summarisesThreeMeasuredRuns() throws Exception {
        List<LoadReport> runs = Arrays.stream(System.getenv("OMS_LOAD_SUMMARY").split(","))
                .map(String::strip)
                .filter(p -> !p.isEmpty())
                .map(Path::of)
                .map(LoadReportWriter::read)
                .toList();

        BaselineSummary summary = BaselineSummary.of(runs);

        String reportDir = System.getenv("OMS_LOAD_REPORT_DIR");
        Path directory = Path.of(reportDir == null || reportDir.isBlank() ? "build/load-reports" : reportDir);
        Files.createDirectories(directory);
        String stem = "baseline-summary-" + summary.orderCount() + "-" + FILE_STAMP.format(Instant.now());
        Path markdown = directory.resolve(stem + ".md");
        Files.writeString(markdown, summary.render());
        Files.writeString(directory.resolve(stem + ".json"), LoadReportWriter.JSON.writeValueAsString(summary));
        System.out.println(summary.render());
        System.out.println("Baseline summary written to " + markdown.toAbsolutePath());
        assertTrue(Files.exists(markdown));
    }
}
