package org.example.oms.profile;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.example.oms.load.LoadReport;
import org.example.oms.load.LoadReportWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Profiles the creates of one load run from their Tempo traces (SPEC-0116 AC-1, AC-2, AC-3).
 *
 * <p>Runs only with {@code OMS_PROFILE_LOAD_REPORT} set to the path of a load run's {@code .json}
 * report. It searches Tempo ({@code OMS_PROFILE_TEMPO_URL}, {@code OMS_PROFILE_TEMPO_AUTH}) for
 * {@link ProfileReportWriter#TRACEQL} over [startedAt − 2 s, startedAt + duration + 10 s], fetches
 * each trace and profiles the creates whose entry span starts within [startedAt, startedAt + duration];
 * the slack only widens the search, so the creates of a following run do not get in. It fails, writing nothing, with fewer than 100 creates. It
 * writes {@code create-path-profile-<label>-<timestamp>.md} and {@code .json} into
 * {@code OMS_PROFILE_REPORT_DIR} ({@code build/profile-reports} by default). The logic is unit-tested
 * in {@code SpanTreeTest}, {@code CreatePathProfileTest}, {@code TempoClientTest} and
 * {@code ProfileReportWriterTest}.
 */
@EnabledIfEnvironmentVariable(named = "OMS_PROFILE_LOAD_REPORT", matches = ".+")
class CreatePathProfileRunnerTest {

    /** Ids per Tempo search; a window that returns this many is split. */
    private static final int SEARCH_LIMIT = 1000;

    @Test
    void profilesTheCreatesOfOneLoadRun() {
        Path loadJson = Path.of(System.getenv("OMS_PROFILE_LOAD_REPORT").strip());
        LoadReport load = LoadReportWriter.read(loadJson);
        Instant start = load.startedAt().minusSeconds(2);
        Instant end = load.startedAt().plus(load.duration()).plusSeconds(10);
        TempoClient tempo = TempoClient.fromEnvironment(System.getenv());

        List<String> ids = tempo.search(ProfileReportWriter.TRACEQL, start, end, SEARCH_LIMIT);
        List<SpanTree> traces = new ArrayList<>();
        for (String id : ids) {
            traces.add(SpanTree.parse(tempo.trace(id)));
        }
        Instant runEnd = load.startedAt().plus(load.duration());
        List<SpanTree> own = CreatePathProfile.startingWithin(traces, load.startedAt(), runEnd);
        CreatePathProfile profile = CreatePathProfile.of(own);

        ProfileReport report = new ProfileReport(load.label(), load.concurrency(), load.orderCount(),
                load.startedAt(), load.duration(), loadJson.getFileName().toString(), load.provenance(),
                load.invalidReasons(), tempo.baseUrl(), ProfileReportWriter.TRACEQL, start, end, ids.size(),
                ids.size() - own.size(), profile, profile.verdict());
        Path markdown = ProfileReportWriter.write(report, reportDirectory());
        System.out.println(ProfileReportWriter.render(report));
        if (!load.valid()) {
            System.out.println("WARNING: the load run is not valid: " + load.invalidReasons());
        }
        System.out.println("Create path profile written to " + markdown.toAbsolutePath());
        assertTrue(Files.exists(markdown));
    }

    static Path reportDirectory() {
        String directory = System.getenv("OMS_PROFILE_REPORT_DIR");
        return Path.of(directory == null || directory.isBlank() ? "build/profile-reports" : directory);
    }
}
