package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.images.builder.Transferable;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * Every OMS alert rule fires when its signal crosses the threshold for the rule's pending period,
 * and stays quiet when it does not (SPEC-0100 AC-5). The Grafana rules in
 * {@code grafana/provisioning/alerting/oms-rules.yml} are converted mechanically into Prometheus
 * alerting rules ({@code (<query A>) <op of C> <threshold of C>}, same {@code for} and labels) and
 * evaluated by {@code promtool test rules} against the synthetic series in
 * {@code src/test/resources/alerting/rule-tests.yml}. The alert name is the rule uid with {@code -}
 * replaced by {@code _}.
 */
@Tag("integration")
class AlertRuleEvaluationTest {

    static final String PROMETHEUS_IMAGE = "prom/prometheus:v3.5.0";
    private static final Path RULE_TESTS = Path.of("src", "test", "resources", "alerting", "rule-tests.yml");
    private static final Map<String, String> OPERATORS = Map.of("gt", ">", "lt", "<");

    @Test
    void rulesFireOnlyWhenTheirThresholdIsCrossed() throws IOException {
        String output = promtool(prometheusRules(AlertRulesProvisioningTest.RULES), Files.readString(RULE_TESTS));

        assertTrue(output.contains("SUCCESS") && output.contains("PROMTOOL_EXIT=0"), "promtool test rules failed:\n" + output);
    }

    /** The Grafana rules file as a Prometheus rules file, one alerting rule per Grafana rule. */
    @SuppressWarnings("unchecked")
    static String prometheusRules(Path grafanaRules) throws IOException {
        Map<String, Object> file = AlertRulesProvisioningTest.load(grafanaRules);
        List<Map<String, Object>> groups = new ArrayList<>();
        for (Map<String, Object> group : (List<Map<String, Object>>) file.get("groups")) {
            List<Map<String, Object>> rules = new ArrayList<>();
            for (Map<String, Object> rule : (List<Map<String, Object>>) group.get("rules")) {
                rules.add(prometheusRule(rule));
            }
            Map<String, Object> converted = new LinkedHashMap<>();
            converted.put("name", group.get("name"));
            converted.put("interval", group.get("interval"));
            converted.put("rules", rules);
            groups.add(converted);
        }
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        return new Yaml(options).dump(Map.of("groups", groups));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> prometheusRule(Map<String, Object> rule) {
        String uid = (String) rule.get("uid");
        String expr = null;
        String comparison = null;
        for (Map<String, Object> query : (List<Map<String, Object>>) rule.get("data")) {
            var model = (Map<String, Object>) query.get("model");
            if ("A".equals(query.get("refId"))) {
                expr = (String) model.get("expr");
            } else if (query.get("refId").equals(rule.get("condition"))) {
                if (!"threshold".equals(model.get("type")) || !"A".equals(model.get("expression"))) {
                    throw new IllegalStateException(uid + ": the condition must be a threshold on A");
                }
                var conditions = (List<Map<String, Object>>) model.get("conditions");
                var evaluator = (Map<String, Object>) conditions.getFirst().get("evaluator");
                String operator = OPERATORS.get((String) evaluator.get("type"));
                if (conditions.size() != 1 || operator == null) {
                    throw new IllegalStateException(uid + ": unsupported threshold " + conditions);
                }
                comparison = operator + " " + ((List<Object>) evaluator.get("params")).getFirst();
            }
        }
        if (expr == null || comparison == null) {
            throw new IllegalStateException(uid + ": needs query A and threshold " + rule.get("condition"));
        }
        Map<String, Object> converted = new LinkedHashMap<>();
        converted.put("alert", uid.replace('-', '_'));
        converted.put("expr", "(" + expr + ") " + comparison);
        converted.put("for", rule.get("for"));
        converted.put("labels", rule.get("labels"));
        return converted;
    }

    /** Runs {@code promtool test rules} on the two files and returns its output with its exit code. */
    static String promtool(String rules, String tests) {
        try (GenericContainer<?> promtool = new GenericContainer<>(PROMETHEUS_IMAGE)
                .withCopyToContainer(Transferable.of(rules), "/work/rules.yml")
                .withCopyToContainer(Transferable.of(tests), "/work/rule-tests.yml")
                .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/bin/sh"))
                .withCommand("-c", "promtool test rules /work/rule-tests.yml; echo PROMTOOL_EXIT=$?")
                .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(2)))) {
            promtool.start();
            return promtool.getLogs();
        }
    }
}
