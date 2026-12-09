package org.example.oms.profile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Compares the concurrency-1 and concurrency-8 profiles (SPEC-0116 AC-3): for each path the
 * concurrency-8 verdict names, whether its self time grows with concurrency or stays flat.
 *
 * <p>Runs only with {@code OMS_PROFILE_COMPARE} set to {@code <c1 profile .json>,<c8 profile .json>}.
 * It fails, writing nothing, unless the first profile ran at a lower concurrency than the second. It
 * writes {@code create-path-comparison-<timestamp>.md} and {@code .json} into
 * {@code OMS_PROFILE_REPORT_DIR} ({@code build/profile-reports} by default). The logic is
 * {@link CreatePathProfile#compare}, unit-tested in {@code CreatePathProfileTest}.
 */
@EnabledIfEnvironmentVariable(named = "OMS_PROFILE_COMPARE", matches = ".+")
class CreatePathComparisonRunnerTest {

    @Test
    void comparesConcurrencyOneWithEight() {
        List<Path> files = Arrays.stream(System.getenv("OMS_PROFILE_COMPARE").split(","))
                .map(String::strip)
                .filter(p -> !p.isEmpty())
                .map(Path::of)
                .toList();
        assertEquals(2, files.size(), "OMS_PROFILE_COMPARE takes two profiles: <c1 .json>,<c8 .json>");
        ProfileReport c1 = ProfileReportWriter.read(files.get(0));
        ProfileReport c8 = ProfileReportWriter.read(files.get(1));
        assertTrue(c1.concurrency() < c8.concurrency(),
                "the first profile must run at the lower concurrency: " + c1.concurrency() + " vs " + c8.concurrency());

        ComparisonReport comparison = ComparisonReport.of(c1, files.get(0).getFileName().toString(),
                c8, files.get(1).getFileName().toString(), Instant.now());
        Path markdown = ProfileReportWriter.write(comparison, CreatePathProfileRunnerTest.reportDirectory());
        System.out.println(ProfileReportWriter.render(comparison));
        System.out.println("Create path comparison written to " + markdown.toAbsolutePath());
        assertTrue(Files.exists(markdown));
    }
}
