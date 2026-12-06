package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.Ports;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Grafana, at the version {@code docker-compose.yml} runs, provisions the OMS alert rules, contact
 * point and notification policy from the repository files (SPEC-0100 AC-1), keeps them in step with
 * the files across a restart and refuses edits from the UI (AC-6). No Mimir is needed: nothing here
 * evaluates a query.
 */
@Tag("integration")
class AlertingProvisioningContainerTest {

    private static final Path COMPOSE = Path.of("..", "docker-compose.yml");
    private static final String WEBHOOK_URL = "http://example.invalid/";
    private static final String PASSWORD = "secret";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private GenericContainer<?> grafana;

    @BeforeEach
    void startGrafana() throws IOException {
        grafana = new GenericContainer<>("grafana/grafana:" + composeGrafanaTag())
                .withExposedPorts(3000)
                .withEnv("GF_SECURITY_ADMIN_PASSWORD", PASSWORD)
                .withEnv("OMS_ALERT_WEBHOOK_URL", WEBHOOK_URL)
                .withCopyFileToContainer(MountableFile.forHostPath("grafana/provisioning"), "/etc/grafana/provisioning")
                .withCopyFileToContainer(MountableFile.forHostPath("grafana/dashboards"), "/etc/grafana/dashboards")
                .waitingFor(Wait.forHttp("/api/health").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)));
        grafana.start();
    }

    @AfterEach
    void stopGrafana() {
        if (grafana != null) {
            grafana.stop();
        }
    }

    @Test
    void rulesAreProvisionedReadOnlyInFolderOms() throws Exception {
        JsonNode rules = awaitRules(list -> list.size() >= AlertRulesProvisioningTest.RULE_UIDS.size());

        String omsFolder = omsFolderUid();
        Set<String> uids = new HashSet<>();
        for (JsonNode rule : rules) {
            String uid = rule.get("uid").asString();
            uids.add(uid);
            assertEquals(omsFolder, rule.get("folderUID").asString(), uid + " folder");
            assertEquals("file", rule.path("provenance").asString(), uid + " provenance");
            assertTrue(Set.of("critical", "warning").contains(rule.path("labels").path("severity").asString()), uid + " severity");
            for (String annotation : List.of("summary", "description", "runbook_url", "__dashboardUid__", "__panelId__")) {
                assertTrue(!rule.path("annotations").path(annotation).asString().isBlank(), uid + " annotation " + annotation);
            }
        }
        assertEquals(AlertRulesProvisioningTest.RULE_UIDS, uids);
        // The annotation templates reach Grafana unchanged (no environment expansion of $values).
        assertTrue(rule(rules, "oms-outbox-stuck").path("annotations").path("summary").asString().contains("{{ $values.A }}"),
                "the summary template survives provisioning: " + rule(rules, "oms-outbox-stuck").path("annotations"));

        JsonNode contactPoints = get("/api/v1/provisioning/contact-points?name=oms-webhook");
        assertEquals(1, contactPoints.size(), contactPoints.toString());
        assertEquals("oms-webhook", contactPoints.get(0).get("uid").asString());
        assertEquals("webhook", contactPoints.get(0).get("type").asString());
        assertEquals("file", contactPoints.get(0).path("provenance").asString());
        assertEquals(WEBHOOK_URL, contactPoints.get(0).path("settings").path("url").asString(), "URL from OMS_ALERT_WEBHOOK_URL");

        JsonNode policy = get("/api/v1/provisioning/policies");
        assertEquals("oms-webhook", policy.get("receiver").asString());
        assertTrue(policy.toString().contains("grafana_folder") && policy.toString().contains("\"OMS\""), policy.toString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void rulesFollowTheFilesAfterARestart() throws Exception {
        awaitRules(list -> list.size() == AlertRulesProvisioningTest.RULE_UIDS.size());
        String removed = "oms-pretrade-config-refusals";
        String renamed = "oms-outbox-stuck";

        Map<String, Object> file = AlertRulesProvisioningTest.load(AlertRulesProvisioningTest.RULES);
        var group = ((List<Map<String, Object>>) file.get("groups")).getFirst();
        var rules = (List<Map<String, Object>>) group.get("rules");
        rules.removeIf(rule -> removed.equals(rule.get("uid")));
        rules.stream().filter(rule -> renamed.equals(rule.get("uid"))).findFirst().orElseThrow()
                .put("title", "OMS outbox stuck (renamed)");
        file.put("deleteRules", List.of(Map.of("orgId", 1, "uid", removed)));
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        grafana.copyFileToContainer(Transferable.of(new Yaml(options).dump(file)), "/etc/grafana/provisioning/alerting/oms-rules.yml");

        restart();

        Set<String> expected = new HashSet<>(AlertRulesProvisioningTest.RULE_UIDS);
        expected.remove(removed);
        JsonNode after = awaitRules(list -> uids(list).equals(expected));
        assertEquals(expected, uids(after));
        assertEquals("OMS outbox stuck (renamed)", rule(after, renamed).get("title").asString());
        assertEquals(404, request("GET", "/api/v1/provisioning/alert-rules/" + removed, null).statusCode());
    }

    @Test
    void editingAProvisionedRuleIsRefused() throws Exception {
        awaitRules(list -> list.size() == AlertRulesProvisioningTest.RULE_UIDS.size());
        String folder = omsFolderUid();
        JsonNode group = get("/api/ruler/grafana/api/v1/rules/" + folder + "/oms");
        ObjectNode edited = (ObjectNode) group.deepCopy();
        for (JsonNode rule : edited.get("rules")) {
            ObjectNode alert = (ObjectNode) rule.get("grafana_alert");
            if ("oms-outbox-stuck".equals(alert.get("uid").asString())) {
                alert.put("title", "OMS outbox stuck (edited in the UI)");
            }
        }

        // What the Grafana UI sends when a rule of the group is saved.
        HttpResponse<String> response = request("POST", "/api/ruler/grafana/api/v1/rules/" + folder, edited.toString());

        assertTrue(response.statusCode() >= 400 && response.statusCode() < 500,
                "editing a provisioned rule must be refused, got " + response.statusCode() + " " + response.body());
        assertEquals("OMS outbox stuck", get("/api/v1/provisioning/alert-rules/oms-outbox-stuck").get("title").asString());
    }

    static String composeGrafanaTag() throws IOException {
        Matcher m = Pattern.compile("(?m)^\\s+image:\\s*grafana/grafana:(\\S+)\\s*$").matcher(Files.readString(COMPOSE));
        if (!m.find()) {
            throw new IllegalStateException("no grafana/grafana image in " + COMPOSE);
        }
        return m.group(1);
    }

    private String omsFolderUid() throws Exception {
        List<String> uids = new ArrayList<>();
        for (JsonNode folder : get("/api/folders")) {
            if ("OMS".equals(folder.get("title").asString())) {
                uids.add(folder.get("uid").asString());
            }
        }
        assertEquals(1, uids.size(), "exactly one folder titled OMS, shared by dashboards and rules: " + uids);
        return uids.getFirst();
    }

    private void restart() throws Exception {
        DockerClientFactory.instance().client().restartContainerCmd(grafana.getContainerId()).exec();
        Instant deadline = Instant.now().plus(Duration.ofMinutes(3));
        while (Instant.now().isBefore(deadline)) {
            try {
                if (request("GET", "/api/health", null).statusCode() == 200) {
                    return;
                }
            } catch (IOException | IllegalStateException notYet) {
                // still restarting
            }
            Thread.sleep(1000);
        }
        throw new AssertionError("Grafana did not come back after the restart");
    }

    private JsonNode awaitRules(Predicate<JsonNode> ready) throws Exception {
        Instant deadline = Instant.now().plus(Duration.ofMinutes(2));
        JsonNode rules = null;
        while (Instant.now().isBefore(deadline)) {
            try {
                rules = get("/api/v1/provisioning/alert-rules");
                if (ready.test(rules)) {
                    return rules;
                }
            } catch (IOException | IllegalStateException notYet) {
                // provisioning still running
            }
            Thread.sleep(1000);
        }
        throw new AssertionError("provisioned alert rules not as expected: " + rules);
    }

    private static Set<String> uids(JsonNode rules) {
        Set<String> uids = new HashSet<>();
        rules.forEach(rule -> uids.add(rule.get("uid").asString()));
        return uids;
    }

    private static JsonNode rule(JsonNode rules, String uid) {
        for (JsonNode rule : rules) {
            if (uid.equals(rule.get("uid").asString())) {
                return rule;
            }
        }
        throw new AssertionError("no rule " + uid);
    }

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> response = request("GET", path, null);
        if (response.statusCode() / 100 != 2) { // the ruler API answers 202
            throw new IllegalStateException("GET " + path + " -> " + response.statusCode() + " " + response.body());
        }
        return JSON.readTree(response.body());
    }

    private HttpResponse<String> request(String method, String path, String body) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Basic " + Base64.getEncoder()
                        .encodeToString(("admin:" + PASSWORD).getBytes(StandardCharsets.UTF_8)))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** The host port is looked up each time: a restart may publish 3000 on a different one. */
    private String baseUrl() {
        Ports.Binding[] bindings = DockerClientFactory.instance().client()
                .inspectContainerCmd(grafana.getContainerId()).exec()
                .getNetworkSettings().getPorts().getBindings().get(ExposedPort.tcp(3000));
        if (bindings == null || bindings.length == 0) {
            throw new IllegalStateException("port 3000 not published yet");
        }
        return "http://" + grafana.getHost() + ":" + bindings[0].getHostPortSpec();
    }
}
