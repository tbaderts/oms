package org.example.oms.admin;

import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * Audits every redrive call that reaches a redrive service (SPEC-0099): one {@code [redrive]} log
 * line naming the principal, the kind, the target and the outcome (INFO when redriven, WARN
 * otherwise; the same fields in the MDC for the OTLP log export), and one increment of
 * {@code oms.admin.redrive{kind,outcome}}. There is no redrive history table; this line is the
 * history.
 */
@Slf4j
@Component
public class RedriveAudit {

    static final String METRIC = "oms.admin.redrive";

    /** What was redriven. */
    public enum Kind { OUTBOX, COMMAND }

    /** How a redrive call ended; the counter's {@code outcome} tag. */
    public enum Outcome { REDRIVEN, NOT_FOUND, NOT_PARKED, NOT_REDRIVABLE, UNAVAILABLE, ERROR }

    private final MeterRegistry meterRegistry;

    public RedriveAudit(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /** Writes the audit line and counts the call. {@code detail} may be empty. */
    public void record(Kind kind, String target, Outcome outcome, String principal, String detail) {
        MDC.put("redrive.kind", kind.name());
        MDC.put("redrive.target", target);
        MDC.put("redrive.outcome", outcome.name());
        String previousPrincipal = MDC.get("principal");
        MDC.put("principal", principal);
        try {
            String format = "[redrive] kind={} target={} outcome={} principal={} {}";
            Object[] args = {kind, target, outcome, principal, detail == null ? "" : detail};
            if (outcome == Outcome.REDRIVEN) {
                log.info(format, args);
            } else {
                log.warn(format, args);
            }
        } finally {
            MDC.remove("redrive.kind");
            MDC.remove("redrive.target");
            MDC.remove("redrive.outcome");
            if (previousPrincipal == null) {
                MDC.remove("principal");
            } else {
                MDC.put("principal", previousPrincipal);
            }
        }
        Counter.builder(METRIC)
                .description("Operator redrive calls by kind and outcome (SPEC-0099)")
                .tag("kind", kind.name())
                .tag("outcome", outcome.name())
                .register(meterRegistry)
                .increment();
    }
}
