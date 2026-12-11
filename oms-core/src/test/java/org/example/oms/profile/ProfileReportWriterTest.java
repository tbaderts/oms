package org.example.oms.profile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.example.oms.load.Provenance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SPEC-0116 AC-1, AC-2, AC-3: the profile and comparison reports, in Markdown and JSON. */
class ProfileReportWriterTest {

    static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    static final Instant STARTED = Instant.parse("2026-12-10T09:00:00Z");

    static ProfileReport report(String label, int concurrency, CreatePathProfile profile) {
        Provenance provenance = new Provenance(SHA, Instant.parse("2026-12-10T08:00:00Z"), true, true,
                "sha256:core", Instant.parse("2026-12-10T08:30:00Z"), "sha256:sim", Instant.parse("2026-12-10T08:31:00Z"),
                "Windows 11, 16 processors, Docker 29.1");
        return new ProfileReport(label, concurrency, 500, STARTED, Duration.ofSeconds(12), "load-baseline-20261210-090000.json",
                provenance, List.of(), "http://localhost:3200", ProfileReportWriter.TRACEQL,
                STARTED.minusSeconds(2), STARTED.plusSeconds(22), 101, 1, profile, profile.verdict());
    }

    static CreatePathProfile profile(double total, double... tasks) {
        return CreatePathProfile.of(CreatePathProfileTest.repeat(100, i -> CreatePathProfileTest.create(total, tasks)));
    }

    @Test
    void writesProvenanceQueryAndWindow() {
        String md = ProfileReportWriter.render(report("profile-c8", 8, profile(100, 40, 30, 20)));

        assertTrue(md.contains("# Create path profile: profile-c8"), md);
        assertTrue(md.contains(SHA), "the commit");
        assertTrue(md.contains("clean tree, on origin/main"), md);
        assertTrue(md.contains("sha256:core"), "the oms-core image");
        assertTrue(md.contains("| Concurrency (creates in flight) | 8 |"), md);
        assertTrue(md.contains("load-baseline-20261210-090000.json"), "the load run it profiles");
        assertTrue(md.contains("`" + ProfileReportWriter.TRACEQL + "`"), "the TraceQL query");
        assertTrue(md.contains("2026-12-10T08:59:58Z .. 2026-12-10T09:00:22Z"), "the window");
        assertTrue(md.contains("| Traces found | 101 (dropped, not a create starting within the run: 1; creates profiled: 100) |"), md);
        assertTrue(md.contains("| Load run valid | yes |"), md);
    }

    @Test
    void writesPerSpanTableAndUnattributed() {
        String md = ProfileReportWriter.render(report("profile-c8", 8, profile(100, 40, 30, 20)));

        assertTrue(md.contains("| Span path | Traces | Median | p99 | Median self | p99 self | Mean self per create |"), md);
        assertTrue(md.contains("| `" + CreatePathProfileTest.PIPELINE + " > task T0` | 100 | 40.00 | 40.00 | 40.00 | 40.00 | 40.00 |"), md);
        assertTrue(md.contains("| Unattributed (entry span self time) | 100 | | | 1.00 | 1.00 |"), md);
        assertTrue(md.contains("| Entry span (`" + SpanTree.ENTRY_NAME + "`) | 100 | 100.00 | 100.00 |"), md);
        assertTrue(md.contains("Basis: median self time"), md);
        assertTrue(md.contains("1. `" + CreatePathProfileTest.PIPELINE + " > task T0`: 40.00 ms (40.0% of the create)"), md);
        assertTrue(md.contains("Together 70.00 ms of 100.00 ms (70.0%)"), md);
        assertTrue(md.contains("| Before the processor (intake, binding, controller) | 0 | 0.00 | 0.00 |"), md);
    }

    @Test
    void writesTheGapsAroundTheProcessor() {
        CreatePathProfile profile = CreatePathProfile.of(CreatePathProfileTest.repeat(100, i -> SpanTree.of(List.of(
                CreatePathProfileTest.span("e", null, SpanTree.ENTRY_NAME, 0, 60),
                CreatePathProfileTest.span("s", "e", "secured request", 0.5, 59.5),
                CreatePathProfileTest.span("c", "s", "OrderCreateCommandProcessor#process", 43, 53),
                CreatePathProfileTest.span("p", "c", "pipeline OrderCreationPipeline", 43.5, 52.5)))));

        String md = ProfileReportWriter.render(report("profile-c1", 1, profile));

        assertTrue(md.contains("## Around the processor (ms)"), md);
        assertTrue(md.contains("| Before the processor (intake, binding, controller) | 100 | 42.50 | 42.50 |"), md);
        assertTrue(md.contains("| After the processor (dispatch commit, command log, response) | 100 | 6.50 | 6.50 |"), md);
    }

    @Test
    void roundTripsProfileThroughJson(@TempDir Path directory) throws Exception {
        ProfileReport report = report("profile-c1", 1, profile(70, 10, 29, 20));

        Path md = ProfileReportWriter.write(report, directory);
        Path json = directory.resolve(md.getFileName().toString().replace(".md", ".json"));

        assertEquals("create-path-profile-profile-c1-20261210-090000.md", md.getFileName().toString());
        assertTrue(Files.readString(md).startsWith("# Create path profile: profile-c1"));
        assertEquals(report, ProfileReportWriter.read(json));
    }

    @Test
    void writesComparisonWithGrowth(@TempDir Path directory) throws Exception {
        ProfileReport c1 = report("profile-c1", 1, profile(70, 10, 29, 20));
        ProfileReport c8 = report("profile-c8", 8, profile(100, 40, 30, 20));

        ComparisonReport comparison = ComparisonReport.of(c1, "c1.json", c8, "c8.json", Instant.parse("2026-12-10T10:00:00Z"));
        Path md = ProfileReportWriter.write(comparison, directory);

        String text = Files.readString(md);
        assertEquals("create-path-comparison-20261210-100000.md", md.getFileName().toString());
        assertTrue(text.contains("| `" + CreatePathProfileTest.PIPELINE + " > task T0` | 10.00 | 40.00 | 4.00 | 30.00 | grows |"), text);
        assertTrue(text.contains("| `" + CreatePathProfileTest.PIPELINE + " > task T1` | 29.00 | 30.00 | 1.03 | 1.00 | flat |"), text);
        assertTrue(text.contains("c1.json") && text.contains("c8.json"), "names both profiles");
        assertEquals(comparison, ProfileReportWriter.readComparison(directory.resolve("create-path-comparison-20261210-100000.json")));
    }
}
