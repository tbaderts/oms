package org.example.oms.service;

import java.util.regex.Pattern;

import org.example.oms.model.OutboxMessage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import io.micrometer.tracing.CurrentTraceContext;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import lombok.extern.slf4j.Slf4j;

/**
 * Carries a command's trace across the outbox (SPEC-0148): the W3C {@code traceparent} written on an
 * {@link OutboxMessage} when it is staged, and made current again when the relay publishes it. The publish
 * is then part of the command's trace and takes its sampling decision.
 */
@Component
@Slf4j
public class OutboxTraceContext {

    /** Version 00, trace id, span id, flags; an id of only zeros is invalid. */
    private static final Pattern TRACE_PARENT =
            Pattern.compile("00-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}");

    private final Tracer tracer;

    @Autowired
    public OutboxTraceContext(ObjectProvider<Tracer> tracer) {
        this(tracer.getIfAvailable(() -> Tracer.NOOP));
    }

    public OutboxTraceContext(Tracer tracer) {
        this.tracer = tracer;
    }

    /** The {@code traceparent} of this thread's current span, sampled or not; null without one. */
    public String current() {
        Span span = tracer.currentSpan();
        if (span == null) {
            return null;
        }
        TraceContext context = span.context();
        String traceParent = "00-" + context.traceId() + "-" + context.spanId()
                + (Boolean.TRUE.equals(context.sampled()) ? "-01" : "-00");
        return isValid(traceParent) ? traceParent : null;
    }

    /**
     * Makes the row's stored context this thread's current one until the scope is closed. Without one, or
     * with a value that is not a {@code traceparent}, the scope does nothing and the publish starts a new trace.
     */
    public CurrentTraceContext.Scope open(OutboxMessage row) {
        String traceParent = row.getTraceParent();
        if (traceParent == null) {
            return CurrentTraceContext.Scope.NOOP;
        }
        if (!isValid(traceParent)) {
            log.debug("Outbox row {}: stored trace context is not a traceparent, publishing in a new trace", row.getId());
            return CurrentTraceContext.Scope.NOOP;
        }
        String[] parts = traceParent.split("-");
        TraceContext context = tracer.traceContextBuilder()
                .traceId(parts[1])
                .spanId(parts[2])
                .sampled((Integer.parseInt(parts[3], 16) & 1) == 1)
                .build();
        return tracer.currentTraceContext().newScope(context);
    }

    private static boolean isValid(String traceParent) {
        return TRACE_PARENT.matcher(traceParent).matches();
    }
}
