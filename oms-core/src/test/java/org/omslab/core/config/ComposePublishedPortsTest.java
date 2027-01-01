package org.omslab.core.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

/**
 * SPEC-0201: the local stack runs with development passwords, so its ports are published on
 * {@code 127.0.0.1} only. Docker opens a port without an address on every network interface.
 */
class ComposePublishedPortsTest {

    private static final Path COMPOSE = Path.of("..", "docker-compose.yml");
    private static final Path PAGE = Path.of("..", "oms-knowledge-base", "infrastructure", "local-docker-stack.md");
    private static final String LOCALHOST = "127.0.0.1";

    /** A variable with a default, such as {@code ${PGADMIN_PORT:-5050}}. */
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{\\w+:-([^}]*)}");
    private static final Pattern PORT = Pattern.compile("\\b\\d{4,5}\\b");

    @Test
    void everyPublishedPortIsBoundToLocalhost() throws IOException {
        Map<String, Map<String, Object>> services = services(Files.readString(COMPOSE));

        assertThat(services.values()).as("services with published ports").anyMatch(service -> service.containsKey("ports"));
        assertThat(openPorts(services)).as("ports open to the network: write \"127.0.0.1:<host>:<container>\"").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "3000:3000", "\"${PGADMIN_PORT:-5050}:80\"", "\"0.0.0.0:8080:80\"", "\"[::]:8080:80\"", "3000",
            "{target: 80, published: 8080}", "{target: 80, published: 8080, host_ip: 0.0.0.0}"})
    void anOpenPortIsReported(String entry) {
        assertThat(openPorts(servicesWithPort(entry))).singleElement().asString()
                .startsWith("web: ").contains(PORT.matcher(entry).results().findFirst().orElseThrow().group());
    }

    /** Such a service has no published ports: it listens on the computer's own addresses. */
    @Test
    void aServiceOnTheHostNetworkIsReported() {
        assertThat(openPorts(services("services:\n  web:\n    network_mode: host\n"))).containsExactly("web: network_mode host");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"127.0.0.1:8080:80\"", "\"127.0.0.1:${PGADMIN_PORT:-5050}:80\"", "{target: 80, published: 8080, host_ip: 127.0.0.1}"})
    void aPortOnLocalhostIsNotReported(String entry) {
        assertThat(openPorts(servicesWithPort(entry))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"127.0.0.1:8080:80\"", "\"127.0.0.1:${PGADMIN_PORT:-8080}:80\"", "{target: 80, published: 8080, host_ip: 127.0.0.1}"})
    void theHostPortIsReadFromBothForms(String entry) {
        assertThat(ports(servicesWithPort(entry).get("web"))).extracting(ComposePublishedPortsTest::hostPort).containsExactly("8080");
    }

    /** A port that changes in one of the two places only makes the page wrong. */
    @Test
    void theHostPortsAreThoseOfTheStackPage() throws IOException {
        Set<String> published = services(Files.readString(COMPOSE)).values().stream()
                .flatMap(service -> ports(service).stream())
                .map(ComposePublishedPortsTest::hostPort)
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(portsOnThePage()).isEqualTo(published);
    }

    @Test
    void theStackPageSaysWhoCanReachThePorts() throws IOException {
        assertThat(section("Who can reach the ports")).contains(LOCALHOST, "ssh -L", "http://alloy:4318");
    }

    /** As "service: entry", every published port that is not bound to {@code 127.0.0.1}, and every service on the host network. */
    private static List<String> openPorts(Map<String, Map<String, Object>> services) {
        List<String> open = new ArrayList<>();
        services.forEach((name, service) -> {
            if ("host".equals(service.get("network_mode"))) {
                open.add(name + ": network_mode host");
            }
            ports(service).stream().filter(port -> !isOnLocalhost(port)).forEach(port -> open.add(name + ": " + port));
        });
        return open;
    }

    private static boolean isOnLocalhost(Object port) {
        return port instanceof Map<?, ?> longForm
                ? LOCALHOST.equals(longForm.get("host_ip"))
                : String.valueOf(port).startsWith(LOCALHOST + ":");
    }

    /** {@code published} of the long form, or the second to last part of {@code [address:]host:container}. */
    private static String hostPort(Object port) {
        if (port instanceof Map<?, ?> longForm) {
            return String.valueOf(longForm.get("published"));
        }
        String[] parts = VARIABLE.matcher(String.valueOf(port)).replaceAll("$1").split(":");
        return parts[parts.length - 2];
    }

    /** The third column of the service table; "none" stands for a service without a published port. */
    private static Set<String> portsOnThePage() throws IOException {
        return section("Services").lines()
                .filter(line -> line.startsWith("|"))
                .map(line -> line.split("\\|")[3].strip())
                .filter(cell -> !cell.startsWith("none"))
                .flatMap(cell -> PORT.matcher(cell).results().map(match -> match.group()))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /** The text below a second-level heading of the page, empty without that heading. */
    private static String section(String heading) throws IOException {
        String[] parts = Files.readString(PAGE).split("\n## " + heading + "\n", 2);
        return parts.length < 2 ? "" : parts[1].split("\n## ", 2)[0];
    }

    private static List<?> ports(Map<String, Object> service) {
        return (List<?>) service.getOrDefault("ports", List.of());
    }

    private static Map<String, Map<String, Object>> servicesWithPort(String entry) {
        return services("services:\n  web:\n    ports:\n      - " + entry + "\n");
    }

    private static Map<String, Map<String, Object>> services(String compose) {
        Map<String, Map<String, Map<String, Object>>> file = new Yaml().load(compose);
        return file.get("services");
    }
}
