package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.example.oms.testsupport.KnownMeters;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.yaml.snakeyaml.Yaml;

import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The dashboards Grafana provisions are the JSON files in {@code oms-core/grafana/dashboards}
 * (SPEC-0038 AC-4), and every OMS and exporter metric they query exists (AC-5, SPEC-0133). "OMS Overview"
 * opens with the cockpit row of health tiles (SPEC-0133 AC-1). The live check, that every query returns
 * data in the compose stack, is in {@code scripts/lgtm-smoke-test.ps1}.
 */
class GrafanaDashboardsTest extends AbstractFillFlowIntegrationTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    private static final Path PROVIDER = Path.of("grafana", "provisioning", "dashboards", "oms.yml");
    private static final Set<String> DATASOURCES = Set.of("oms-mimir", "oms-loki", "oms-tempo");
    private static final Map<String, String> EXPECTED = Map.of(
            "oms-overview.json", "oms-overview",
            "oms-services.json", "oms-services",
            "oms-pipeline.json", "oms-pipeline", // SPEC-0082
            "oms-infrastructure.json", "oms-infrastructure"); // SPEC-0133

    /** The cockpit health tiles (SPEC-0133): tile title -> the service_name its query reads. */
    private static final Map<String, String> HEALTH_TILES = Map.of(
            "oms-core", "oms-core",
            "oms-query", "oms-query",
            "oms-streaming-service", "oms-streaming-service",
            "oms-exchange-simulator", "oms-exchange-simulator",
            "oms-price-service", "oms-price-service",
            "Kafka broker", "kafka",
            "Postgres primary", "postgres",
            "Postgres replica", "postgres-replica");

    @Autowired MeterRegistry meterRegistry;

    @Test
    @SuppressWarnings("unchecked")
    void dashboardsAreProvisionedFromTheRepository() throws IOException {
        Map<String, Object> provider;
        try (InputStream in = Files.newInputStream(PROVIDER)) {
            provider = new Yaml().load(in);
        }
        var providers = (List<Map<String, Object>>) provider.get("providers");
        assertEquals(1, providers.size());
        assertEquals("OMS", providers.getFirst().get("folder"));
        assertEquals(false, providers.getFirst().get("allowUiUpdates"));
        assertEquals("/etc/grafana/dashboards", ((Map<String, Object>) providers.getFirst().get("options")).get("path"));

        for (var expected : EXPECTED.entrySet()) {
            JsonNode dashboard = read(expected.getKey());
            assertEquals(expected.getValue(), dashboard.get("uid").asString(), expected.getKey());
            assertFalse(dashboard.get("title").asString().isBlank());
            for (JsonNode datasource : datasources(dashboard)) {
                assertTrue(DATASOURCES.contains(datasource.get("uid").asString()),
                        expected.getKey() + " uses datasource " + datasource);
            }
        }
    }

    @Test
    void everyOmsMetricInTheDashboardsExists() throws Exception {
        createLiveOrder(); // the SLA timers and the command counter are created by an order's flow
        // The relay's publish timer (SPEC-0082) is created by its first send, after the order commits.
        awaitUntil(() -> meterRegistry.find("oms.outbox.publish").timer() != null, "the outbox publish timer");

        // Also the meters only another profile or a first occurrence registers (SPEC-0100), the other
        // services' meters and the Kafka and Postgres exporter metrics (SPEC-0133).
        Set<String> meters = KnownMeters.ofStack(meterRegistry);
        Pattern metric = Pattern.compile("\\b((?:oms|simulator|pg)_[a-z_]+|kafka_(?:dead_letters|brokers|consumergroup|topic)[a-z_]*)");

        for (String file : EXPECTED.keySet()) {
            for (JsonNode target : targets(read(file))) {
                if (!target.has("expr") || !"oms-mimir".equals(target.get("datasource").get("uid").asString())) {
                    continue;
                }
                Matcher m = metric.matcher(target.get("expr").asString());
                while (m.find()) {
                    String name = m.group(1);
                    String base = name.replaceFirst("_(bucket|count|sum|max)$", "");
                    assertTrue(meters.contains(name) || meters.contains(base),
                            file + " queries " + name + ", which no OMS service or exporter provides; known: " + meters);
                }
            }
        }
    }

    @Test
    void cockpitRowHasOneHealthTilePerComponent() throws IOException {
        List<JsonNode> panels = new ArrayList<>();
        read("oms-overview.json").get("panels").forEach(panels::add);
        panels.sort(java.util.Comparator.comparingInt((JsonNode p) -> p.path("gridPos").path("y").asInt())
                .thenComparingInt(p -> p.path("gridPos").path("x").asInt()));

        JsonNode first = panels.getFirst();
        assertEquals("row", first.path("type").asString(), "the first panel of OMS Overview is a row");
        assertEquals("Cockpit", first.path("title").asString());

        Map<String, JsonNode> tiles = new java.util.HashMap<>();
        for (JsonNode panel : panels.subList(1, panels.size())) {
            if ("row".equals(panel.path("type").asString())) {
                break; // the cockpit row ends at the next row
            }
            if (HEALTH_TILES.containsKey(panel.path("title").asString())) {
                tiles.put(panel.path("title").asString(), panel);
            }
        }
        assertEquals(HEALTH_TILES.keySet(), tiles.keySet(), "health tiles in the cockpit row");

        for (var tile : tiles.entrySet()) {
            JsonNode panel = tile.getValue();
            assertEquals("stat", panel.path("type").asString(), tile.getKey());
            assertEquals(1, panel.path("targets").size(), tile.getKey() + ": one query");
            String expr = panel.path("targets").get(0).path("expr").asString();
            assertTrue(expr.contains("service_name=\"" + HEALTH_TILES.get(tile.getKey()) + "\""), tile.getKey() + " reads its service: " + expr);
            assertTrue(expr.contains("last_over_time(") && expr.contains("[1m]"), tile.getKey() + " goes stale after a minute: " + expr);
            assertTrue(expr.endsWith("or on() vector(0)"), tile.getKey() + " reads 0, not empty, when the component is gone: " + expr);
            String mappings = panel.path("fieldConfig").path("defaults").path("mappings").toString();
            assertTrue(mappings.contains("\"UP\"") && mappings.contains("\"DOWN\""), tile.getKey() + " maps 1/0 to UP/DOWN: " + mappings);
        }
    }

    private static JsonNode read(String file) throws IOException {
        return JsonMapper.builder().build().readTree(Files.readString(DASHBOARDS.resolve(file)));
    }

    private static List<JsonNode> targets(JsonNode dashboard) {
        List<JsonNode> targets = new ArrayList<>();
        dashboard.get("panels").forEach(panel -> {
            panel.path("targets").forEach(targets::add);
            panel.path("panels").forEach(inner -> inner.path("targets").forEach(targets::add)); // a collapsed row
        });
        return targets;
    }

    private static List<JsonNode> datasources(JsonNode dashboard) {
        List<JsonNode> datasources = new ArrayList<>();
        dashboard.get("panels").forEach(panel -> {
            if ("row".equals(panel.path("type").asString())) {
                return; // a row only groups panels and holds no query (SPEC-0082)
            }
            datasources.add(panel.get("datasource"));
            panel.path("targets").forEach(target -> datasources.add(target.get("datasource")));
        });
        dashboard.path("templating").path("list").forEach(variable -> datasources.add(variable.get("datasource")));
        return datasources;
    }
}
