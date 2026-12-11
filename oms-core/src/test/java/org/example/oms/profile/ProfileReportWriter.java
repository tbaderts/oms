package org.example.oms.profile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import org.example.oms.load.Provenance;

import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes create-path profiles and their comparison as Markdown, with JSON beside (SPEC-0116):
 * {@code create-path-profile-<label>-<timestamp>.md} and {@code create-path-comparison-<timestamp>.md}.
 * Times are in ms with 2 decimals.
 */
public final class ProfileReportWriter {

    /** The creates of oms-core: its command API server span with the creation pipeline below (design D1). */
    public static final String TRACEQL = "{ resource.service.name = \"oms-core\" && name = \"" + SpanTree.ENTRY_NAME
            + "\" } >> { name = \"" + SpanTree.CREATE_PIPELINE + "\" }";

    private static final DateTimeFormatter FILE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    private ProfileReportWriter() {}

    /** Writes the profile as Markdown and JSON into the directory; returns the Markdown file. */
    public static Path write(ProfileReport report, Path directory) {
        String stem = "create-path-profile-" + report.label() + "-" + FILE_STAMP.format(report.loadStartedAt());
        return write(directory, stem, render(report), report);
    }

    /** Writes the comparison as Markdown and JSON into the directory; returns the Markdown file. */
    public static Path write(ComparisonReport report, Path directory) {
        String stem = "create-path-comparison-" + FILE_STAMP.format(report.createdAt());
        return write(directory, stem, render(report), report);
    }

    private static Path write(Path directory, String stem, String markdown, Object json) {
        Path file = directory.resolve(stem + ".md");
        try {
            Files.createDirectories(directory);
            Files.writeString(file, markdown);
            Files.writeString(directory.resolve(stem + ".json"), JSON.writeValueAsString(json));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write profile report " + file, e);
        }
        return file;
    }

    public static ProfileReport read(Path json) {
        return read(json, ProfileReport.class);
    }

    public static ComparisonReport readComparison(Path json) {
        return read(json, ComparisonReport.class);
    }

    private static <T> T read(Path json, Class<T> type) {
        try {
            return JSON.readValue(Files.readString(json), type);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + json, e);
        }
    }

    public static String render(ProfileReport report) {
        CreatePathProfile profile = report.profile();
        StringBuilder md = new StringBuilder();
        md.append("# Create path profile: ").append(report.label()).append("\n\n");
        md.append("## Load run\n\n| Setting | Value |\n|---|---|\n");
        row(md, "Run", report.label() + ", started " + report.loadStartedAt() + ", "
                + ms(report.loadDuration().toNanos() / 1e6) + " ms");
        row(md, "Load report", report.loadReport());
        row(md, "Orders", String.valueOf(report.orderCount()));
        row(md, "Concurrency (creates in flight)", String.valueOf(report.concurrency()));
        Provenance provenance = report.provenance();
        if (provenance != null) {
            row(md, "Commit", provenance.gitSha() + " (" + tree(provenance) + ")");
            row(md, "oms-core image", provenance.omsCoreImage() + ", created " + provenance.omsCoreImageCreated());
            row(md, "Host", provenance.host());
        }
        row(md, "Load run valid", report.loadInvalidReasons().isEmpty() ? "yes" : "no: " + String.join("; ", report.loadInvalidReasons()));

        md.append("\n## Query\n\n| Setting | Value |\n|---|---|\n");
        row(md, "Tempo", report.tempoUrl());
        row(md, "TraceQL", "`" + report.traceQl() + "`");
        row(md, "Window", report.windowStart() + " .. " + report.windowEnd());
        row(md, "Traces found", report.tracesFound() + " (dropped, not a create starting within the run: " + report.outsideRun()
                + "; creates profiled: " + profile.traceCount() + ")");

        md.append("\n## Per span (ms)\n\n");
        md.append("Self time is a span's duration minus the time its child spans cover. Medians and p99 are over the "
                + "creates a path appears in, nearest rank; the mean self per create is over all creates.\n\n");
        md.append("| Span path | Traces | Median | p99 | Median self | p99 self | Mean self per create |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|\n");
        md.append("| Entry span (`").append(SpanTree.ENTRY_NAME).append("`) | ").append(profile.traceCount()).append(" | ")
                .append(ms(profile.entryMedianMillis())).append(" | ").append(ms(profile.entryP99Millis())).append(" | | | ")
                .append(ms(profile.entryMeanMillis())).append(" |\n");
        md.append("| Unattributed (entry span self time) | ").append(profile.traceCount()).append(" | | | ")
                .append(ms(profile.unattributedMedianMillis())).append(" | ").append(ms(profile.unattributedP99Millis()))
                .append(" | |\n");
        for (CreatePathProfile.PathStats path : profile.paths()) {
            md.append("| `").append(path.path()).append("` | ").append(path.traces()).append(" | ")
                    .append(ms(path.medianMillis())).append(" | ").append(ms(path.p99Millis())).append(" | ")
                    .append(ms(path.medianSelfMillis())).append(" | ").append(ms(path.p99SelfMillis())).append(" | ")
                    .append(ms(path.meanSelfPerCreateMillis())).append(" |\n");
        }

        CreatePathProfile.ProcessorGaps gaps = profile.processorGaps();
        md.append("\n## Around the processor (ms)\n\n");
        md.append("Time inside `secured request` before the `OrderCreateCommandProcessor#process` span starts and after it "
                + "ends, per create; together they are most of the self time of `secured request`.\n\n");
        md.append("| Gap | Traces | Median | p99 |\n|---|---:|---:|---:|\n");
        md.append("| Before the processor (intake, binding, controller) | ").append(gaps.traces()).append(" | ")
                .append(ms(gaps.beforeMedianMillis())).append(" | ").append(ms(gaps.beforeP99Millis())).append(" |\n");
        md.append("| After the processor (dispatch commit, command log, response) | ").append(gaps.traces()).append(" | ")
                .append(ms(gaps.afterMedianMillis())).append(" | ").append(ms(gaps.afterP99Millis())).append(" |\n");

        CreatePathProfile.Verdict verdict = report.verdict();
        md.append("\n## Where the time goes (AC-3)\n\n");
        boolean median = CreatePathProfile.MEDIAN.equals(verdict.basis());
        md.append(median
                ? "Basis: median self time, against the median entry duration.\n\n"
                : "Basis: mean self time per create, against the mean entry duration. The median self times "
                        + "of all paths together fell short of half the median entry duration, and medians do not add up.\n\n");
        int rank = 1;
        for (String path : verdict.paths()) {
            double self = profile.path(path)
                    .map(p -> median ? p.medianSelfMillis() : p.meanSelfPerCreateMillis())
                    .orElse(path.equals(SpanTree.ENTRY_NAME) ? profile.unattributedMedianMillis() : 0.0);
            md.append(rank++).append(". `").append(path).append("`: ").append(ms(self)).append(" ms (")
                    .append(percent(self, verdict.entryMillis())).append(" of the create)\n");
        }
        md.append("\nTogether ").append(ms(verdict.coveredMillis())).append(" ms of ").append(ms(verdict.entryMillis()))
                .append(" ms (").append(percent(verdict.coveredMillis(), verdict.entryMillis())).append(")")
                .append(verdict.reachedHalf() ? ".\n" : ": no prefix reaches half.\n");
        return md.toString();
    }

    public static String render(ComparisonReport report) {
        CreatePathProfile.Comparison comparison = report.comparison();
        StringBuilder md = new StringBuilder();
        md.append("# Create path comparison: concurrency 1 and 8\n\n| Setting | Value |\n|---|---|\n");
        row(md, "Concurrency 1", report.c1Label() + ", " + report.c1Profile() + ", commit " + report.c1Commit());
        row(md, "Concurrency 8", report.c8Label() + ", " + report.c8Profile() + ", commit " + report.c8Commit());
        row(md, "Basis", CreatePathProfile.MEDIAN.equals(comparison.basis()) ? "median self time" : "mean self time per create");
        md.append("\nThe paths the concurrency-8 profile names (AC-3). A path **grows** when its self time at "
                + "concurrency 8 is at least twice that at concurrency 1 and at least 1 ms more; otherwise it is **flat**.\n\n");
        md.append("| Span path | c1 (ms) | c8 (ms) | Ratio | Delta (ms) | Trend |\n|---|---:|---:|---:|---:|---|\n");
        for (CreatePathProfile.Growth row : comparison.rows()) {
            md.append("| `").append(row.path()).append("` | ").append(ms(row.c1Millis())).append(" | ")
                    .append(ms(row.c8Millis())).append(" | ").append(row.ratio() == null ? "n/a" : ms(row.ratio()))
                    .append(" | ").append(ms(row.deltaMillis())).append(" | ").append(row.trend()).append(" |\n");
        }
        return md.toString();
    }

    private static String tree(Provenance provenance) {
        String clean = Boolean.TRUE.equals(provenance.treeClean()) ? "clean tree" : "tree NOT clean";
        String main = Boolean.TRUE.equals(provenance.onOriginMain()) ? "on origin/main" : "NOT on origin/main";
        return clean + ", " + main;
    }

    private static void row(StringBuilder md, String setting, String value) {
        md.append("| ").append(setting).append(" | ").append(value).append(" |\n");
    }

    static String ms(double millis) {
        return String.format(Locale.ROOT, "%.2f", millis);
    }

    private static String percent(double part, double whole) {
        return whole <= 0 ? "n/a" : String.format(Locale.ROOT, "%.1f%%", 100 * part / whole);
    }
}
