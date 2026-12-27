package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.example.oms.integration.RuleCaseEvaluator.Rule;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

/**
 * Every OMS alert rule fires when its signal crosses the threshold for the rule's pending period,
 * and stays quiet when it does not (SPEC-0100 AC-5, SPEC-0168 AC-5). The Grafana rules in
 * {@code grafana/provisioning/alerting/oms-rules.yml} are converted mechanically
 * ({@code (<query A>) <op of C> <threshold of C>}, same {@code for} and labels) and evaluated by
 * {@link RuleCaseEvaluator} on the Mimir version and configuration of the compose stack, against the
 * synthetic series in {@code src/test/resources/alerting/rule-tests.yml}. The alert name is the rule
 * uid with {@code -} replaced by {@code _}.
 */
@Tag("integration")
class AlertRuleEvaluationTest {

    private static final int MIMIR_PORT = 9009;
    private static final Path RULE_TESTS = Path.of("src", "test", "resources", "alerting", "rule-tests.yml");
    private static final Path COMPOSE = Path.of("..", "docker-compose.yml");
    private static final Path MIMIR_CONFIG = Path.of("mimir-config.yml");
    private static final Map<String, String> OPERATORS = Map.of("gt", ">", "lt", "<");

    @Test
    void rulesFireOnlyWhenTheirThresholdIsCrossed() throws Exception {
        Map<String, Rule> rules = rules(AlertRulesProvisioningTest.RULES);

        RuleCaseEvaluator.Result result;
        try (GenericContainer<?> mimir = mimir()) {
            mimir.start();
            String url = "http://" + mimir.getHost() + ":" + mimir.getMappedPort(MIMIR_PORT);
            result = new RuleCaseEvaluator(url, rules).evaluate(AlertRulesProvisioningTest.load(RULE_TESTS));
        }

        assertEquals(List.of(), result.failures(), result.failures().size() + " of " + result.assertions() + " assertions are wrong");
        assertEquals(rules.keySet(), result.fired(), "every rule has a case in which it fires");
    }

    /** The stack's Mimir, with a tenant per case instead of the single one. */
    @SuppressWarnings("unchecked")
    private static GenericContainer<?> mimir() throws IOException {
        var services = (Map<String, Map<String, Object>>) AlertRulesProvisioningTest.load(COMPOSE).get("services");
        String config = Files.readString(MIMIR_CONFIG);
        String multiTenant = config.replace("multitenancy_enabled: false", "multitenancy_enabled: true");
        if (multiTenant.equals(config)) {
            throw new IllegalStateException(MIMIR_CONFIG + " no longer sets multitenancy_enabled: false");
        }
        return new GenericContainer<>((String) services.get("mimir").get("image"))
                .withCopyToContainer(Transferable.of(multiTenant), "/etc/mimir/mimir-config.yaml")
                .withCommand("-config.file=/etc/mimir/mimir-config.yaml")
                .withExposedPorts(MIMIR_PORT)
                .waitingFor(Wait.forHttp("/ready").forPort(MIMIR_PORT).withStartupTimeout(Duration.ofMinutes(2)));
    }

    /** The Grafana rules by alert name. */
    @SuppressWarnings("unchecked")
    private static Map<String, Rule> rules(Path grafanaRules) throws IOException {
        Map<String, Rule> rules = new TreeMap<>();
        for (Map<String, Object> group : (List<Map<String, Object>>) AlertRulesProvisioningTest.load(grafanaRules).get("groups")) {
            for (Map<String, Object> rule : (List<Map<String, Object>>) group.get("rules")) {
                rules.put(((String) rule.get("uid")).replace('-', '_'), rule(rule));
            }
        }
        return rules;
    }

    @SuppressWarnings("unchecked")
    private static Rule rule(Map<String, Object> rule) {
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
        return new Rule("(" + expr + ") " + comparison,
                RuleCaseEvaluator.duration((String) rule.get("for")), (Map<String, String>) rule.get("labels"));
    }
}
