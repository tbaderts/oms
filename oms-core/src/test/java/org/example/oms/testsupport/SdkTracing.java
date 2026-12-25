package org.example.oms.testsupport;

import org.example.oms.integration.CapturingSpanExporter;

import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.samplers.Sampler;

/** The application's tracing stack without Spring: every root is sampled, a child follows its parent. */
public final class SdkTracing {

    public final CapturingSpanExporter exporter = new CapturingSpanExporter();
    public final Tracer tracer;
    public final ObservationRegistry observations = ObservationRegistry.create();

    public SdkTracing() {
        this(Sampler.alwaysOn());
    }

    public SdkTracing(Sampler root) {
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .setSampler(Sampler.parentBased(root))
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        tracer = new OtelTracer(provider.get("test"), new OtelCurrentTraceContext(), event -> { });
        observations.observationConfig().observationHandler(new DefaultTracingObservationHandler(tracer));
    }
}
