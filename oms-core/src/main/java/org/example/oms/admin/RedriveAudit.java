package org.example.oms.admin;

import java.util.LinkedHashMap;
import java.util.Map;

import org.example.oms.model.CommandOutcome;
import org.example.oms.service.commandlog.CommandLogWriter;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * Audits every redrive call that reaches a redrive service (SPEC-0099): one {@code [redrive]} log
 * line naming the principal, the kind, the target and the outcome (INFO when redriven, WARN
 * otherwise; the same fields in the MDC for the OTLP log export), and one increment of
 * {@code oms.admin.redrive{kind,outcome}}. The lasting record is the row it writes to the command log
 * (SPEC-0146); losing that row changes neither the line nor the redrive's answer.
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
    private final CommandLogWriter commandLog;

    public RedriveAudit(MeterRegistry meterRegistry, CommandLogWriter commandLog) {
        this.meterRegistry = meterRegistry;
        this.commandLog = commandLog;
    }

    /** Writes the audit line, counts the call and writes its row; call it with no transaction open. {@code detail} may be empty, {@code orderId} null. */
    public void record(Kind kind, String target, Outcome outcome, String principal, String detail, String orderId) {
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
        writeRow(kind, target, outcome, principal, detail, orderId);
    }

    /** The call as a command-log row: the redrive's own outcome is in the reason and the payload. */
    private void writeRow(Kind kind, String target, Outcome outcome, String principal, String detail, String orderId) {
        boolean hasDetail = detail != null && !detail.isBlank();
        Map<String, String> call = new LinkedHashMap<>();
        call.put("kind", kind.name());
        call.put("target", target);
        call.put("result", outcome.name());
        if (hasDetail) {
            call.put("detail", detail);
        }
        String type = switch (kind) {
            case OUTBOX -> "OutboxRedrive";
            case COMMAND -> "CommandRedrive";
        };
        CommandOutcome logged = switch (outcome) {
            case REDRIVEN -> CommandOutcome.APPLIED;
            case NOT_FOUND, NOT_PARKED, NOT_REDRIVABLE -> CommandOutcome.REFUSED;
            case UNAVAILABLE, ERROR -> CommandOutcome.FAILED;
        };
        commandLog.redrive(type, logged, outcome + " " + target + (hasDetail ? ": " + detail : ""), call, principal, orderId);
    }
}
