package org.example.oms.integration;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;

/**
 * Keeps every span the application exports, so a test can check parent and child spans, names,
 * attributes and status (SPEC-0082). Boot's OpenTelemetry auto-configuration hands finished spans to
 * every {@link SpanExporter} bean; a test imports one through a plain nested class with an {@code @Bean}
 * method (not a {@code @Configuration}, which component scanning would add to every test context), so it
 * stays out of every other test's context.
 */
public final class CapturingSpanExporter implements SpanExporter {

    private final List<SpanData> spans = new CopyOnWriteArrayList<>();

    @Override
    public CompletableResultCode export(Collection<SpanData> batch) {
        spans.addAll(batch);
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode flush() {
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
        return CompletableResultCode.ofSuccess();
    }

    public List<SpanData> spans() {
        return List.copyOf(spans);
    }

    public List<SpanData> inTrace(String traceId) {
        return spans.stream().filter(s -> s.getTraceId().equals(traceId)).toList();
    }

    /** Waits until a span matches and returns it. */
    public SpanData await(Predicate<SpanData> condition, Duration timeout, String description)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            Optional<SpanData> match = spans.stream().filter(condition).findFirst();
            if (match.isPresent()) {
                return match.get();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out after " + timeout + " waiting for span: " + description
                + "; captured " + spans.stream().map(SpanData::getName).distinct().toList());
    }

    /** The span's parent in the captured set, if it was captured. */
    public Optional<SpanData> parentOf(SpanData span) {
        return spans.stream()
                .filter(s -> s.getTraceId().equals(span.getTraceId())
                        && s.getSpanId().equals(span.getParentSpanId()))
                .findFirst();
    }

    /** Whether {@code ancestor} is on the parent chain of {@code span}. */
    public boolean isAncestor(SpanData ancestor, SpanData span) {
        Optional<SpanData> current = parentOf(span);
        while (current.isPresent()) {
            if (current.get().getSpanId().equals(ancestor.getSpanId())) {
                return true;
            }
            current = parentOf(current.get());
        }
        return false;
    }

    public List<SpanData> childrenOf(SpanData parent) {
        return spans.stream()
                .filter(s -> s.getTraceId().equals(parent.getTraceId())
                        && s.getParentSpanId().equals(parent.getSpanId()))
                .toList();
    }

    public static String attribute(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }
}
