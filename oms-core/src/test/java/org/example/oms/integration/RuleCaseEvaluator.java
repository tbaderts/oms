package org.example.oms.integration;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Evaluates the alert cases of {@code rule-tests.yml} on a real Mimir (SPEC-0168). Every case is a
 * tenant of its own: its series are pushed over OTLP with timestamps in the recent past, and a rule
 * fires at a moment when its expression has returned the series at every evaluation step for at least
 * the rule's {@code for}.
 */
final class RuleCaseEvaluator {

    /** How far back a case starts. The cases are shorter, and Mimir accepts samples this old. */
    private static final Duration CASE_START = Duration.ofMinutes(45);

    private static final Pattern DURATION_PART = Pattern.compile("(\\d+)([smh])");
    private static final Pattern DURATION = Pattern.compile("(?:\\d+[smh])+");
    private static final Pattern MISSING = Pattern.compile("_(?:x(\\d+))?");
    private static final Pattern VALUE = Pattern.compile("(-?[\\d.]+)([+-][\\d.]+)?(?:x(\\d+))?");
    private static final Pattern SERIES = Pattern.compile("\\s*([\\w:]+)\\s*(?:\\{(.*)})?\\s*");
    private static final Pattern LABEL = Pattern.compile("(\\w+)\\s*=\\s*\"([^\"]*)\"");

    /** An alert rule: it fires for the series that {@code expr} returns for at least {@code pending}. */
    record Rule(String expr, Duration pending, Map<String, String> labels) {}

    /** What the cases showed: the wrong assertions, their total, and the rules that fired when expected to. */
    record Result(int assertions, List<String> failures, Set<String> fired) {}

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = new JsonMapper();
    private final String baseUrl;
    private final Map<String, Rule> rules;

    RuleCaseEvaluator(String baseUrl, Map<String, Rule> rules) {
        this.baseUrl = baseUrl;
        this.rules = rules;
    }

    @SuppressWarnings("unchecked")
    Result evaluate(Map<String, Object> ruleTests) throws IOException, InterruptedException {
        Duration interval = duration((String) ruleTests.get("evaluation_interval"));
        Instant start = Instant.now().minus(CASE_START).truncatedTo(ChronoUnit.MINUTES);
        List<String> failures = new ArrayList<>();
        Set<String> fired = new HashSet<>();
        int assertions = 0;
        int tenant = 0;
        for (Map<String, Object> ruleCase : (List<Map<String, Object>>) ruleTests.get("tests")) {
            String tenantId = "case-" + tenant++;
            push(tenantId, start, ruleCase);
            for (Map<String, Object> assertion : (List<Map<String, Object>>) ruleCase.get("alert_rule_test")) {
                String alert = (String) assertion.get("alertname");
                Rule rule = rules.get(alert);
                if (rule == null) {
                    throw new IllegalArgumentException(ruleCase.get("name") + ": unknown alert " + alert);
                }
                Duration at = duration((String) assertion.get("eval_time"));
                Map<Map<String, String>, Set<Long>> steps = query(tenantId, rule.expr(), start, at, interval);
                List<Map<String, String>> actual = firing(steps, rule, at, interval);
                List<Map<String, String>> expected = expected(assertion);
                assertions++;
                if (!sameAlerts(expected, actual)) {
                    failures.add("%s, %s at %s: expected %s, got %s"
                            .formatted(ruleCase.get("name"), alert, assertion.get("eval_time"), expected, actual));
                } else if (!expected.isEmpty()) {
                    fired.add(alert);
                }
            }
        }
        return new Result(assertions, failures, fired);
    }

    /** The label sets of the alerts that fire {@code at} that time after the start of the case. */
    static List<Map<String, String>> firing(Map<Map<String, String>, Set<Long>> steps, Rule rule, Duration at, Duration interval) {
        long step = interval.toSeconds();
        long now = at.toSeconds() - at.toSeconds() % step;
        List<Map<String, String>> alerts = new ArrayList<>();
        steps.forEach((labels, seconds) -> {
            if (!seconds.contains(now)) {
                return;
            }
            long since = now;
            while (seconds.contains(since - step)) {
                since -= step;
            }
            if (now - since >= rule.pending().toSeconds()) {
                Map<String, String> alert = new TreeMap<>(labels);
                alert.remove("__name__");
                alert.putAll(rule.labels());
                alerts.add(alert);
            }
        });
        return alerts;
    }

    static boolean sameAlerts(List<Map<String, String>> expected, List<Map<String, String>> actual) {
        List<Map<String, String>> left = new ArrayList<>(actual);
        return expected.size() == actual.size() && expected.stream().allMatch(left::remove);
    }

    static Duration duration(String text) {
        if (!DURATION.matcher(text).matches()) {
            throw new IllegalArgumentException("Not a duration: " + text);
        }
        Duration total = Duration.ZERO;
        for (Matcher part = DURATION_PART.matcher(text); part.find(); ) {
            long amount = Long.parseLong(part.group(1));
            total = total.plus(switch (part.group(2)) {
                case "s" -> Duration.ofSeconds(amount);
                case "m" -> Duration.ofMinutes(amount);
                default -> Duration.ofHours(amount);
            });
        }
        return total;
    }

    /** The samples of a series: {@code a+bxn} is a, a+b, … (n+1 samples), {@code _xn} n missing ones (null). */
    static List<Double> values(String notation) {
        List<Double> values = new ArrayList<>();
        for (String token : notation.trim().split("\\s+")) {
            Matcher missing = MISSING.matcher(token);
            Matcher value = VALUE.matcher(token);
            if (missing.matches()) {
                int count = missing.group(1) == null ? 1 : Integer.parseInt(missing.group(1));
                for (int i = 0; i < count; i++) {
                    values.add(null);
                }
            } else if (value.matches()) {
                double first = Double.parseDouble(value.group(1));
                double increment = value.group(2) == null ? 0 : Double.parseDouble(value.group(2));
                int repeats = value.group(3) == null ? 0 : Integer.parseInt(value.group(3));
                for (int i = 0; i <= repeats; i++) {
                    values.add(first + increment * i);
                }
            } else {
                throw new IllegalArgumentException("Not a series value: " + token);
            }
        }
        return values;
    }

    /** One series of a case as an OTLP gauge, or null when it has no sample at all. */
    static Map<String, Object> gauge(String series, List<Double> values, Instant start, Duration interval) {
        Matcher matcher = SERIES.matcher(series);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Not a series: " + series);
        }
        List<Map<String, Object>> attributes = new ArrayList<>();
        for (Matcher label = LABEL.matcher(matcher.group(2) == null ? "" : matcher.group(2)); label.find(); ) {
            attributes.add(Map.of("key", label.group(1), "value", Map.of("stringValue", label.group(2))));
        }
        List<Map<String, Object>> points = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            if (values.get(i) != null) {
                long seconds = start.plus(interval.multipliedBy(i)).getEpochSecond();
                points.add(Map.of("timeUnixNano", seconds + "000000000", "asDouble", values.get(i), "attributes", attributes));
            }
        }
        return points.isEmpty() ? null : Map.of("name", matcher.group(1), "gauge", Map.of("dataPoints", points));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, String>> expected(Map<String, Object> assertion) {
        List<Map<String, String>> alerts = new ArrayList<>();
        var expected = (List<Map<String, Object>>) assertion.get("exp_alerts");
        for (Map<String, Object> alert : expected == null ? List.<Map<String, Object>>of() : expected) {
            Map<String, String> labels = new TreeMap<>();
            ((Map<String, Object>) alert.getOrDefault("exp_labels", Map.of())).forEach((k, v) -> labels.put(k, String.valueOf(v)));
            alerts.add(labels);
        }
        return alerts;
    }

    @SuppressWarnings("unchecked")
    private void push(String tenant, Instant start, Map<String, Object> ruleCase) throws IOException, InterruptedException {
        Duration interval = duration((String) ruleCase.get("interval"));
        List<Map<String, Object>> metrics = new ArrayList<>();
        for (Map<String, Object> series : (List<Map<String, Object>>) ruleCase.get("input_series")) {
            Map<String, Object> gauge = gauge((String) series.get("series"),
                    values(String.valueOf(series.get("values"))), start, interval);
            if (gauge != null) {
                metrics.add(gauge);
            }
        }
        if (metrics.isEmpty()) {
            return;
        }
        String body = json.writeValueAsString(Map.of("resourceMetrics",
                List.of(Map.of("scopeMetrics", List.of(Map.of("metrics", metrics))))));
        send(tenant, HttpRequest.newBuilder(URI.create(baseUrl + "/otlp/v1/metrics"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    /** Per returned series the steps, in seconds after the start of the case, at which it is present. */
    private Map<Map<String, String>, Set<Long>> query(String tenant, String expr, Instant start, Duration at, Duration interval)
            throws IOException, InterruptedException {
        String query = "/prometheus/api/v1/query_range?query=" + URLEncoder.encode(expr, StandardCharsets.UTF_8)
                + "&start=" + start.getEpochSecond() + "&end=" + start.plus(at).getEpochSecond()
                + "&step=" + interval.toSeconds();
        JsonNode result = json.readTree(send(tenant, HttpRequest.newBuilder(URI.create(baseUrl + query)).GET()))
                .path("data").path("result");
        Map<Map<String, String>, Set<Long>> steps = new LinkedHashMap<>();
        for (JsonNode series : result) {
            Map<String, String> labels = new TreeMap<>();
            series.path("metric").properties().forEach(label -> labels.put(label.getKey(), label.getValue().asString()));
            Set<Long> seconds = new HashSet<>();
            series.path("values").forEach(sample -> seconds.add(sample.path(0).asLong() - start.getEpochSecond()));
            steps.put(labels, seconds);
        }
        return steps;
    }

    private String send(String tenant, HttpRequest.Builder request) throws IOException, InterruptedException {
        HttpRequest built = request.header("X-Scope-OrgID", tenant).timeout(Duration.ofSeconds(20)).build();
        HttpResponse<String> response = http.send(built, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException(built.uri().getPath() + " answered " + response.statusCode() + ": " + response.body());
        }
        return response.body();
    }
}
