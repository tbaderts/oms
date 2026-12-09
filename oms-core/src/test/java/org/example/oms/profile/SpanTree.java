package org.example.oms.profile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One trace as Tempo returns it from {@code /api/v2/traces/{id}} (OTLP JSON), as a tree of spans
 * (SPEC-0116). Accepts both spellings: {@code resourceSpans}/{@code scopeSpans} and the older
 * {@code batches}/{@code instrumentationLibrarySpans}, with or without the outer {@code trace} object.
 */
public final class SpanTree {

    /** The entry span of a create: oms-core's server span of the command API. */
    public static final String ENTRY_NAME = "http post /api/command/execute";
    /** A create's pipeline: only a trace containing it is a create. */
    public static final String CREATE_PIPELINE = "pipeline OrderCreationPipeline";
    static final String SERVICE = "oms-core";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** A span; children are ordered by start time. */
    public record Span(String spanId, String parentSpanId, String name, String service, String kind,
            long startNanos, long endNanos, List<Span> children) {

        public long durationNanos() {
            return endNanos - startNanos;
        }

        public double durationMillis() {
            return durationNanos() / 1e6;
        }

        /** True when this span or a span below it has this name. */
        boolean hasDescendant(String spanName) {
            return children.stream().anyMatch(c -> c.name().equals(spanName) || c.hasDescendant(spanName));
        }
    }

    private final List<Span> spans;
    private final List<Span> roots;

    private SpanTree(List<Span> spans, List<Span> roots) {
        this.spans = spans;
        this.roots = roots;
    }

    public static SpanTree parse(String json) {
        JsonNode root = JSON.readTree(json);
        JsonNode trace = root.has("trace") ? root.get("trace") : root;
        JsonNode batches = trace.has("resourceSpans") ? trace.get("resourceSpans") : trace.path("batches");
        Map<String, Span> byId = new LinkedHashMap<>();
        for (JsonNode batch : batches) {
            String service = null;
            for (JsonNode attribute : batch.path("resource").path("attributes")) {
                if ("service.name".equals(attribute.path("key").asString())) {
                    service = attribute.path("value").path("stringValue").asString();
                }
            }
            JsonNode scopes = batch.has("scopeSpans") ? batch.get("scopeSpans") : batch.path("instrumentationLibrarySpans");
            for (JsonNode scope : scopes) {
                for (JsonNode span : scope.path("spans")) {
                    String parent = span.path("parentSpanId").asString("");
                    byId.put(span.path("spanId").asString(), new Span(
                            span.path("spanId").asString(),
                            parent.isEmpty() ? null : parent,
                            span.path("name").asString(),
                            service,
                            span.path("kind").asString(""),
                            Long.parseLong(span.path("startTimeUnixNano").asString("0")),
                            Long.parseLong(span.path("endTimeUnixNano").asString("0")),
                            new ArrayList<>()));
                }
            }
        }
        return of(List.copyOf(byId.values()));
    }

    /** A tree from spans whose children lists are empty and mutable; links them by parent span id. */
    public static SpanTree of(List<Span> spans) {
        Map<String, Span> byId = new LinkedHashMap<>();
        spans.forEach(s -> byId.put(s.spanId(), s));
        List<Span> roots = new ArrayList<>();
        for (Span span : byId.values()) {
            Span parent = span.parentSpanId() == null ? null : byId.get(span.parentSpanId());
            if (parent == null) {
                roots.add(span);
            } else {
                parent.children().add(span);
            }
        }
        byId.values().forEach(s -> s.children().sort(Comparator.comparingLong(Span::startNanos)));
        return new SpanTree(List.copyOf(byId.values()), roots);
    }

    public List<Span> spans() {
        return spans;
    }

    /** The first span with this name, in document order. */
    public Optional<Span> find(String name) {
        return spans.stream().filter(s -> s.name().equals(name)).findFirst();
    }

    /** The create's entry span: oms-core's command API server span with the creation pipeline below it. */
    public Optional<Span> createEntry() {
        return spans.stream()
                .filter(s -> ENTRY_NAME.equals(s.name()) && SERVICE.equals(s.service()))
                .filter(s -> s.hasDescendant(CREATE_PIPELINE))
                .findFirst();
    }

    /** Spans without a parent in this trace. */
    public List<Span> roots() {
        return roots;
    }
}
