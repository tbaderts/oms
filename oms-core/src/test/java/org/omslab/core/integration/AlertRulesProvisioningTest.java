package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.omslab.core.testsupport.KnownMeters;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.yaml.snakeyaml.Yaml;

import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The alert rules Grafana provisions from {@code oms-core/grafana/provisioning/alerting} (SPEC-0100
 * AC-2): every metric a rule queries is one oms-core (or, for the dead-letter counters and the
 * replication lag, the named service) registers, every rule reads Mimir, and the notification policy
 * routes every rule to the provisioned contact point. That the rules fire on their thresholds is
 * {@link AlertRuleEvaluationTest}; that Grafana loads them, {@link AlertingProvisioningContainerTest}
 * and {@code scripts/lgtm-smoke-test.ps1}.
 */
class AlertRulesProvisioningTest extends AbstractFillFlowIntegrationTest {

    static final Path ALERTING = Path.of("grafana", "provisioning", "alerting");
    static final Path RULES = ALERTING.resolve("oms-rules.yml");
    static final Path CONTACT_POINTS = ALERTING.resolve("oms-contact-points.yml");
    static final Path POLICIES = ALERTING.resolve("oms-policies.yml");
    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    private static final Path OBSERVABILITY = Path.of("..", "oms-knowledge-base", "infrastructure", "observability.md");
    private static final Path UNKNOWN_METRIC_FIXTURE = Path.of("src", "test", "resources", "alerting", "unknown-metric-rules.yml");

    /** The eight rules of AC-1, the three for the SPEC-0103/0104 signals, the two of SPEC-0133 and the seven of SPEC-0140. */
    static final Set<String> RULE_UIDS = Set.of(
            "oms-outbox-stuck", "oms-outbox-backlog-age", "oms-dead-letters", "oms-dead-letter-failures",
            "oms-replication-lag", "oms-leadership", "oms-core-metrics-absent", "oms-sla-latency",
            "oms-calendar-coverage", "oms-unknown-venue", "oms-pretrade-config-refusals",
            "oms-kafka-consumer-lag", "oms-database-down", // SPEC-0133
            "oms-streaming-not-reading", // SPEC-0176
            "oms-commands-failed", "oms-commands-refused", "oms-command-log-write-failures", // SPEC-0140
            "oms-outbox-backlog-size", "oms-end-of-day-failures", "oms-database-pool-timeouts",
            "oms-venue-fact-refused", "oms-event-log-inconsistent"); // SPEC-0147

    /**
     * Uids of rules removed from the file. Grafana keeps a provisioned rule that merely disappears from
     * the file, so removing a rule means moving its uid from {@link #RULE_UIDS} to here, and the test
     * requires it under {@code deleteRules} (AC-6).
     */
    static final Set<String> RETIRED_UIDS = Set.of();

    /** PromQL keywords and word operators: identifiers that are not metrics. */
    private static final Set<String> PROMQL_WORDS = Set.of("by", "without", "on", "ignoring", "group_left",
            "group_right", "and", "or", "unless", "offset", "bool", "atan2", "inf", "nan");
    private static final Pattern STRING = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*'");
    private static final Pattern SELECTOR = Pattern.compile("\\{[^}]*}");
    private static final Pattern GROUPING = Pattern.compile("\\b(?:by|without|on|ignoring|group_left|group_right)\\s*\\([^)]*\\)");
    /** An identifier that is not a function call (not followed by {@code (}) and not part of a number or duration. */
    private static final Pattern METRIC = Pattern.compile("(?<![\\w.:])([a-zA-Z_:][a-zA-Z0-9_:]*)\\b(?!\\s*\\()");

    @Autowired MeterRegistry meterRegistry;

    @Test
    void everyRuleQueriesAKnownMetric() throws Exception {
        createLiveOrder(); // the SLA timers are created by an order's flow
        Set<String> known = KnownMeters.ofStack(meterRegistry);

        assertEquals(Set.of(), unknownMetrics(RULES, known), "metrics queried by " + RULES + " that no service registers");
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyRuleUsesMimirAndIsRoutedToTheContactPoint() throws IOException {
        Map<String, Object> rulesFile = load(RULES);
        Set<String> uids = new HashSet<>();
        for (Map<String, Object> group : (List<Map<String, Object>>) rulesFile.get("groups")) {
            assertEquals("OMS", group.get("folder"), "group " + group.get("name"));
            for (Map<String, Object> rule : (List<Map<String, Object>>) group.get("rules")) {
                uids.add((String) rule.get("uid"));
                for (Map<String, Object> query : (List<Map<String, Object>>) rule.get("data")) {
                    Object datasource = query.get("datasourceUid");
                    assertTrue("oms-mimir".equals(datasource) || "__expr__".equals(datasource),
                            rule.get("uid") + " query " + query.get("refId") + " reads " + datasource);
                }
                assertTrue(((List<Map<String, Object>>) rule.get("data")).stream()
                        .anyMatch(query -> "oms-mimir".equals(query.get("datasourceUid"))), rule.get("uid") + " reads Mimir");
                assertEquals("C", rule.get("condition"), rule.get("uid") + ": the threshold lives in C");
            }
        }
        assertEquals(RULE_UIDS, uids);

        Map<String, Object> contactPoints = load(CONTACT_POINTS);
        var points = (List<Map<String, Object>>) contactPoints.get("contactPoints");
        assertEquals(1, points.size());
        String receiver = (String) points.getFirst().get("name");
        assertEquals("oms-webhook", receiver);
        var receivers = (List<Map<String, Object>>) points.getFirst().get("receivers");
        assertEquals("webhook", receivers.getFirst().get("type"));
        assertEquals("${OMS_ALERT_WEBHOOK_URL}", ((Map<String, Object>) receivers.getFirst().get("settings")).get("url"));

        Map<String, Object> policies = load(POLICIES);
        var policy = ((List<Map<String, Object>>) policies.get("policies")).getFirst();
        assertEquals(receiver, policy.get("receiver"), "root receiver");
        var routes = (List<Map<String, Object>>) policy.get("routes");
        assertTrue(routes.stream().anyMatch(route -> receiver.equals(route.get("receiver"))
                        && ((List<List<String>>) route.get("object_matchers")).contains(List.of("grafana_folder", "=", "OMS"))),
                "a route grafana_folder = OMS -> " + receiver + " in " + routes);
    }

    @Test
    void anUnknownMetricFailsTheCheck() throws Exception {
        Set<String> known = KnownMeters.ofStack(meterRegistry);

        assertEquals(Set.of("oms_bare_unknown", "oms_no_such_metric"), unknownMetrics(UNKNOWN_METRIC_FIXTURE, known));
    }

    @Test
    @SuppressWarnings("unchecked")
    void noRuleIsBothProvisionedAndDeleted() throws IOException {
        Map<String, Object> rulesFile = load(RULES);
        List<String> uids = new ArrayList<>();
        for (Map<String, Object> group : (List<Map<String, Object>>) rulesFile.get("groups")) {
            for (Map<String, Object> rule : (List<Map<String, Object>>) group.get("rules")) {
                uids.add((String) rule.get("uid"));
            }
        }
        assertEquals(uids.size(), new HashSet<>(uids).size(), "duplicate rule uids: " + uids);
        assertTrue(rulesFile.containsKey("deleteRules"), "the file keeps a deleteRules list for removed rules");
        var deleted = (List<Map<String, Object>>) rulesFile.get("deleteRules");
        Set<Object> deletedUids = new HashSet<>();
        if (deleted != null) {
            for (Map<String, Object> rule : deleted) {
                assertFalse(uids.contains(rule.get("uid")), rule.get("uid") + " is both provisioned and deleted");
                deletedUids.add(rule.get("uid"));
            }
        }
        assertEquals(RULE_UIDS, new HashSet<>(uids), "a rule removed from the file must move from RULE_UIDS to RETIRED_UIDS");
        for (String retired : RETIRED_UIDS) {
            assertTrue(deletedUids.contains(retired), retired + " was removed from the file but is not under deleteRules");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyRuleCarriesItsAnnotationsAndLinksAnExistingPanel() throws IOException {
        Map<String, Object> rulesFile = load(RULES);
        for (Map<String, Object> group : (List<Map<String, Object>>) rulesFile.get("groups")) {
            for (Map<String, Object> rule : (List<Map<String, Object>>) group.get("rules")) {
                String uid = (String) rule.get("uid");
                var labels = (Map<String, Object>) rule.get("labels");
                assertTrue(Set.of("critical", "warning").contains(labels.get("severity")), uid + " severity");
                var annotations = (Map<String, Object>) rule.get("annotations");
                for (String key : List.of("summary", "description", "runbook_url", "__dashboardUid__", "__panelId__")) {
                    assertTrue(annotations.get(key) != null && !annotations.get(key).toString().isBlank(), uid + " " + key);
                }
                assertEquals("https://github.com/tbaderts/oms/blob/main/oms-knowledge-base/infrastructure/observability.md#" + uid,
                        annotations.get("runbook_url"), uid + " runbook");
                JsonNode dashboard = JsonMapper.builder().build()
                        .readTree(Files.readString(DASHBOARDS.resolve(annotations.get("__dashboardUid__") + ".json")));
                int panelId = Integer.parseInt(annotations.get("__panelId__").toString());
                boolean found = false;
                for (JsonNode panel : dashboard.get("panels")) {
                    found |= panel.get("id").asInt() == panelId;
                }
                assertTrue(found, uid + " links panel " + panelId + " of " + annotations.get("__dashboardUid__"));
            }
        }
    }

    /** SPEC-0140 AC-9: the runbook link of every rule leads to a section that exists. */
    @Test
    @SuppressWarnings("unchecked")
    void everyRunbookUrlPointsToAHeadingOfObservability() throws IOException {
        Set<String> headings = new HashSet<>(Files.readAllLines(OBSERVABILITY));
        Set<String> missing = new TreeSet<>();
        for (Map<String, Object> group : (List<Map<String, Object>>) load(RULES).get("groups")) {
            for (Map<String, Object> rule : (List<Map<String, Object>>) group.get("rules")) {
                String url = (String) ((Map<String, Object>) rule.get("annotations")).get("runbook_url");
                String anchor = url.substring(url.indexOf('#') + 1);
                if (!headings.contains("### " + anchor)) {
                    missing.add(anchor);
                }
            }
        }
        assertEquals(Set.of(), missing, "runbook anchors without a heading in " + OBSERVABILITY);
    }

    /** The metric names the Mimir queries of a rules file use that {@code known} does not contain. */
    @SuppressWarnings("unchecked")
    static Set<String> unknownMetrics(Path rulesFile, Set<String> known) throws IOException {
        Set<String> unknown = new TreeSet<>();
        Map<String, Object> file = load(rulesFile);
        for (Map<String, Object> group : (List<Map<String, Object>>) file.get("groups")) {
            for (Map<String, Object> rule : (List<Map<String, Object>>) group.get("rules")) {
                for (Map<String, Object> query : (List<Map<String, Object>>) rule.get("data")) {
                    if (!"oms-mimir".equals(query.get("datasourceUid"))) {
                        continue;
                    }
                    for (String name : metrics((String) ((Map<String, Object>) query.get("model")).get("expr"))) {
                        String base = name.replaceFirst("_(bucket|count|sum|max)$", "");
                        if (!known.contains(name) && !known.contains(base)) {
                            unknown.add(name);
                        }
                    }
                }
            }
        }
        return unknown;
    }

    /**
     * The metric names in a PromQL expression: every identifier left once strings, label selectors
     * and grouping clauses are removed, that is not a function, a keyword or a number or duration.
     */
    static Set<String> metrics(String expr) {
        String withoutStrings = STRING.matcher(expr).replaceAll(" ");
        String stripped = GROUPING.matcher(SELECTOR.matcher(withoutStrings).replaceAll(" ")).replaceAll(" ");
        Set<String> names = new TreeSet<>();
        Matcher m = METRIC.matcher(stripped);
        while (m.find()) {
            if (!PROMQL_WORDS.contains(m.group(1))) {
                names.add(m.group(1));
            }
        }
        return names;
    }

    static Map<String, Object> load(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return new Yaml().load(in);
        }
    }
}
