package org.example.oms.profile;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.example.oms.load.Provenance;

/**
 * One load run's create-path profile (SPEC-0116 AC-1, AC-2, AC-3): what was measured, how the traces
 * were found, and the profile with its verdict.
 *
 * @param label the load run's label, e.g. {@code profile-c8}
 * @param concurrency creates in flight during the load run
 * @param orderCount orders the load run submitted
 * @param loadStartedAt when the load run started
 * @param loadDuration how long the load run took
 * @param loadReport file name of the load run's {@code .json} report
 * @param provenance the load run's provenance (SPEC-0101)
 * @param loadInvalidReasons why the load run is not valid; empty when it is
 * @param tempoUrl the Tempo base URL searched
 * @param traceQl the TraceQL query
 * @param windowStart start of the searched window
 * @param windowEnd end of the searched window
 * @param tracesFound trace ids the search returned
 * @param outsideRun of those, traces dropped because they are not a create that started within the run
 * @param profile the profile of the creates among them
 * @param verdict the profile's AC-3 verdict
 */
public record ProfileReport(
        String label,
        int concurrency,
        int orderCount,
        Instant loadStartedAt,
        Duration loadDuration,
        String loadReport,
        Provenance provenance,
        List<String> loadInvalidReasons,
        String tempoUrl,
        String traceQl,
        Instant windowStart,
        Instant windowEnd,
        int tracesFound,
        int outsideRun,
        CreatePathProfile profile,
        CreatePathProfile.Verdict verdict) {}
