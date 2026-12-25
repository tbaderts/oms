package org.example.oms.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.example.oms.model.OutboxMessage;
import org.example.oms.testsupport.SdkTracing;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.sdk.trace.samplers.Sampler;

/** SPEC-0148: the traceparent an outbox row stores, and what is current when it is opened again. */
class OutboxTraceContextTest {

    private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN = "00f067aa0ba902b7";

    private final SdkTracing tracing = new SdkTracing();
    private final OutboxTraceContext traces = new OutboxTraceContext(tracing.tracer);

    @Test
    void formatsTheCurrentSpan() {
        assertThat(currentIn(tracing)).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-01");
        assertThat(currentIn(new SdkTracing(Sampler.alwaysOff()))).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-00");
    }

    @Test
    void noCurrentSpanGivesNull() {
        assertThat(traces.current()).isNull();
        assertThat(new OutboxTraceContext(Tracer.NOOP).current()).isNull();
    }

    @Test
    void openLeavesNothingCurrentAfterClose() {
        for (String flags : new String[] {"01", "00"}) {
            String stored = "00-" + TRACE + "-" + SPAN + "-" + flags;
            try (var scope = traces.open(row(stored))) {
                assertThat(traces.current()).isEqualTo(stored);
            }
            assertThat(tracing.tracer.currentSpan()).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "garbage", "",
        "00-" + TRACE + "-" + SPAN, // no flags
        "00-" + TRACE + "0-" + SPAN + "-01", // too long
        "00-4BF92F3577B34DA6A3CE929D0E0E4736-" + SPAN + "-01",
        "00-00000000000000000000000000000000-" + SPAN + "-01",
        "00-" + TRACE + "-0000000000000000-01"
    })
    void rejectsWhatIsNotATraceparent(String stored) {
        try (var scope = traces.open(row(stored))) {
            assertThat(tracing.tracer.currentSpan()).isNull();
        }
    }

    private static String currentIn(SdkTracing tracing) {
        Span span = tracing.tracer.nextSpan().start();
        try (var scope = tracing.tracer.withSpan(span)) {
            String current = new OutboxTraceContext(tracing.tracer).current();
            assertThat(current).contains(span.context().traceId()).contains(span.context().spanId());
            return current;
        } finally {
            span.end();
        }
    }

    private static OutboxMessage row(String traceParent) {
        return OutboxMessage.builder().id(1L).traceParent(traceParent).build();
    }
}
