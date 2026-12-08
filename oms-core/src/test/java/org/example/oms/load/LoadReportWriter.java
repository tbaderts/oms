package org.example.oms.load;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes a load-suite run as a Markdown report (SPEC-0024): the run configuration beside the
 * measured throughput and latency percentiles, so a later run of the same shape can be compared.
 * Since SPEC-0101 it also states the run's provenance, its validity as a baseline, the asynchronous
 * leg per hop and this run's limiting hop, and writes the report as JSON beside the Markdown.
 */
public final class LoadReportWriter {

    private static final DateTimeFormatter FILE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    private LoadReportWriter() {}

    /**
     * Writes the report into the directory as {@code load-baseline-<timestamp>.md}, and as
     * {@code load-baseline-<timestamp>.json} beside it; returns the Markdown file.
     */
    public static Path write(LoadReport report, Path directory) {
        String stem = "load-baseline-" + FILE_STAMP.format(report.startedAt());
        Path file = directory.resolve(stem + ".md");
        Path json = directory.resolve(stem + ".json");
        try {
            Files.createDirectories(directory);
            Files.writeString(file, render(report));
            Files.writeString(json, JSON.writeValueAsString(report));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write load report " + file, e);
        }
        return file;
    }

    /** Reads a report back from its JSON file. */
    public static LoadReport read(Path json) {
        try {
            return JSON.readValue(Files.readString(json), LoadReport.class);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read load report " + json, e);
        }
    }

    public static String render(LoadReport report) {
        StringBuilder md = new StringBuilder();
        md.append("# Load suite run — ").append(report.startedAt()).append("\n\n");
        md.append("## Configuration\n\n");
        md.append("| Setting | Value |\n|---|---|\n");
        if (report.label() != null) {
            row(md, "Run", report.label() + (report.warmup() ? ": warm-up (discarded)" : ""));
        }
        row(md, "oms-core", report.baseUrl());
        row(md, "Orders", String.valueOf(report.orderCount()));
        row(md, "Concurrency (creates in flight)", String.valueOf(report.concurrency()));
        row(md, "Fill slices per order", String.valueOf(report.fillSlices()));
        renderProvenance(md, report.provenance());
        renderValidity(md, report);
        md.append("\n## Throughput\n\n");
        md.append("| Measure | Value |\n|---|---|\n");
        row(md, "Duration (s)", format(report.duration().toNanos() / 1e9));
        row(md, "Commands applied", String.valueOf(report.commandsApplied()));
        row(md, "Throughput (commands/s)", format(report.throughputPerSecond()));
        for (Map.Entry<String, Long> state : report.finalStates().entrySet()) {
            row(md, "Orders ending " + state.getKey(), String.valueOf(state.getValue()));
        }
        md.append("\n## Write volume (PostgreSQL WAL)\n\n");
        md.append("| Measure | Value |\n|---|---|\n");
        row(md, "WAL bytes written", report.walBytes() == null ? "n/a" : String.valueOf(report.walBytes()));
        row(md, "WAL bytes per order", format(report.walBytesPerOrder()));
        md.append("\n## Command latency (SLA timers, ms)\n\n");
        md.append("| Timer | Observations | p50 | p95 | p99 |\n|---|---|---|---|---|\n");
        for (Map.Entry<String, LoadReport.Percentiles> timer : report.latencies().entrySet()) {
            LoadReport.Percentiles p = timer.getValue();
            md.append("| ").append(timer.getKey())
                    .append(" | ").append(p.count())
                    .append(" | ").append(format(p.p50Millis()))
                    .append(" | ").append(format(p.p95Millis()))
                    .append(" | ").append(format(p.p99Millis()))
                    .append(" |\n");
        }
        md.append("\nPercentiles are interpolated from this run's histogram bucket deltas, as PromQL's ")
                .append("`histogram_quantile` does; their precision is the bucket bounds.\n");
        renderHops(md, report);
        return md.toString();
    }

    private static void renderProvenance(StringBuilder md, Provenance p) {
        if (p == null) {
            return;
        }
        md.append("\n## Provenance\n\n");
        md.append("| Item | Value |\n|---|---|\n");
        row(md, "Commit", text(p.gitSha()));
        row(md, "Commit time", text(p.commitTime()));
        row(md, "Working tree clean", yesNo(p.treeClean()));
        row(md, "On origin/main", yesNo(p.onOriginMain()));
        row(md, "oms-core image", image(p.omsCoreImage(), p.omsCoreImageCreated()));
        row(md, "exchange-simulator image", image(p.simulatorImage(), p.simulatorImageCreated()));
        row(md, "Host", text(p.host()));
    }

    private static void renderValidity(StringBuilder md, LoadReport report) {
        if (report.provenance() == null && report.invalidReasons().isEmpty() && report.nonFilled().isEmpty()) {
            return;
        }
        md.append("\n## Validity\n\n");
        if (report.valid()) {
            md.append("Valid baseline run: clean committed tree on origin/main, images built after the commit, every")
                    .append(" order FILLED, Kafka commands consistent, stack idle at start.\n");
        } else {
            md.append("**Invalid** as a baseline run:\n\n");
            report.invalidReasons().forEach(reason -> md.append("- ").append(reason).append('\n'));
        }
        if (!report.nonFilled().isEmpty()) {
            md.append("\n| Outcome other than FILLED | Orders |\n|---|---|\n");
            report.nonFilled().forEach((state, count) -> row(md, state, String.valueOf(count)));
        }
        if (!report.nonFilledReasons().isEmpty()) {
            md.append("\n| State: reason | Orders |\n|---|---|\n");
            report.nonFilledReasons().forEach((reason, count) -> row(md, reason, String.valueOf(count)));
        }
    }

    private static void renderHops(StringBuilder md, LoadReport report) {
        if (report.hops().isEmpty()) {
            return;
        }
        md.append("\n## Asynchronous leg\n\n");
        md.append("| Hop | Processed | Rate (msg/s) | Peak backlog | End backlog | Rate source | Backlog source | Note |\n")
                .append("|---|---|---|---|---|---|---|---|\n");
        for (HopFigures hop : report.hops()) {
            md.append("| ").append(hop.hop().label())
                    .append(" | ").append(hop.processed())
                    .append(" | ").append(format(hop.ratePerSecond()))
                    .append(" | ").append(text(hop.peakBacklog()))
                    .append(" | ").append(text(hop.endBacklog()))
                    .append(" | ").append(hop.rateSource())
                    .append(" | ").append(hop.backlogSource())
                    .append(" | ").append(hop.note() == null ? "-" : hop.note())
                    .append(" |\n");
        }
        md.append("\nRates are each hop's processed count over the run's duration (first submit to last terminal")
                .append(" order). Backlogs are sampled during the run; the end backlog is the last sample.\n");
        md.append("\n## Limiting hop (this run)\n\n");
        LimitingHopRule.Verdict verdict = report.limitingHop();
        if (verdict == null) {
            md.append("Not decided.\n");
        } else {
            md.append("**").append(verdict.hop() == null ? "none" : verdict.hop().label()).append("**: ")
                    .append(verdict.reasoning()).append('\n');
        }
    }

    private static String image(String id, Instant created) {
        return id == null ? "n/a" : id + " (created " + text(created) + ")";
    }

    private static String yesNo(Boolean value) {
        return value == null ? "n/a" : value ? "yes" : "no";
    }

    private static String text(Object value) {
        return value == null ? "n/a" : value.toString();
    }

    private static void row(StringBuilder md, String name, String value) {
        md.append("| ").append(name).append(" | ").append(value).append(" |\n");
    }

    private static String format(Double value) {
        return value == null ? "n/a" : String.format(Locale.ROOT, "%.2f", value);
    }
}
