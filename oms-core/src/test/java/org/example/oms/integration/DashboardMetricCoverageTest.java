package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.example.oms.testsupport.SourceMeters;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every metric the OMS services register is read by at least one provisioned dashboard
 * (SPEC-0133 AC-6). Unit test: reads the module sources ({@link SourceMeters}) and the dashboard
 * JSON, no Spring context and no Docker.
 */
class DashboardMetricCoverageTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    private static final Path FIXTURE = Path.of("src", "test", "resources", "fixtures", "dashboards", "partial-coverage.json");

    /**
     * Metrics deliberately on no dashboard, each with the reason. Empty: every registered metric is
     * shown somewhere. Add a name here only with a reason a reviewer can check.
     */
    static final Map<String, String> EXCLUDED = Map.of();

    /** The series names Micrometer derives from a meter name in Mimir (timers, summaries, long task timers). */
    private static final List<String> SUFFIXES = List.of("", "_bucket", "_count", "_sum", "_max",
            "_active", "_active_bucket", "_active_count", "_active_sum", "_active_max");
    private static final Pattern NAME_REGEX = Pattern.compile("__name__\\s*=~\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    @Test
    void everyRegisteredMetricIsOnADashboard() {
        Set<String> registered = SourceMeters.ofRepository().names();

        assertEquals(Set.of(), uncovered(registered, dashboards(), EXCLUDED.keySet()),
                "metrics registered in code that no dashboard in " + DASHBOARDS + " queries; add a panel or an EXCLUDED entry with a reason");
    }

    @Test
    void anUncoveredMetricIsNamed() {
        assertEquals(Set.of("oms_fixture_missing"),
                uncovered(Set.of("oms_fixture_plain", "oms_fixture_timer", "oms_fixture_missing", "oms_fixture_excluded"),
                        List.of(FIXTURE), Set.of("oms_fixture_excluded")));
    }

    @Test
    void excludedMetricsAreStillRegistered() {
        Set<String> stale = new TreeSet<>(EXCLUDED.keySet());
        stale.removeAll(SourceMeters.ofRepository().names());

        assertEquals(Set.of(), stale, "EXCLUDED names that no module registers any more");
    }

    static Set<String> uncovered(Set<String> registered, List<Path> dashboards, Set<String> excluded) {
        List<String> exprs = dashboards.stream().flatMap(file -> mimirExprs(read(file)).stream()).toList();
        Set<String> uncovered = new TreeSet<>();
        for (String name : registered) {
            if (!excluded.contains(name) && exprs.stream().noneMatch(expr -> queries(expr, name))) {
                uncovered.add(name);
            }
        }
        return uncovered;
    }

    private static boolean queries(String expr, String name) {
        for (String suffix : SUFFIXES) {
            if (Pattern.compile("(?<![\\w:])" + Pattern.quote(name + suffix) + "(?![\\w:])").matcher(expr).find()) {
                return true;
            }
        }
        Matcher regex = NAME_REGEX.matcher(expr);
        while (regex.find()) {
            Pattern selector = Pattern.compile(regex.group(1).replace("\\\\", "\\"));
            if (SUFFIXES.stream().anyMatch(suffix -> selector.matcher(name + suffix).matches())) {
                return true;
            }
        }
        return false;
    }

    private static List<Path> dashboards() {
        try (Stream<Path> files = Files.list(DASHBOARDS)) {
            return files.filter(file -> file.toString().endsWith(".json")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> mimirExprs(JsonNode dashboard) {
        List<String> exprs = new ArrayList<>();
        collect(dashboard.path("panels"), exprs);
        return exprs;
    }

    private static void collect(JsonNode panels, List<String> exprs) {
        for (JsonNode panel : panels) {
            collect(panel.path("panels"), exprs); // a collapsed row keeps its panels inside it
            for (JsonNode target : panel.path("targets")) {
                JsonNode datasource = target.has("datasource") ? target.get("datasource") : panel.path("datasource");
                if (target.has("expr") && "oms-mimir".equals(datasource.path("uid").asString())) {
                    exprs.add(target.get("expr").asString());
                }
            }
        }
    }

    private static JsonNode read(Path file) {
        try {
            return JsonMapper.builder().build().readTree(Files.readString(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
