package org.example.oms.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.example.oms.admin.RedriveAudit.Kind;
import org.example.oms.admin.RedriveAudit.Outcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0099 AC-7: one audit line and one counter increment per redrive call. */
class RedriveAuditTest {

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(RedriveAudit.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final RedriveAudit audit = new RedriveAudit(registry);

    @BeforeEach
    void attach() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(logs);
    }

    @Test
    void logsPrincipalKindTargetOutcomeAndCounts() {
        audit.record(Kind.OUTBOX, "outbox/42", Outcome.REDRIVEN, "ops-1", "orderId=O-1");
        audit.record(Kind.COMMAND, "commands.oms-core.DLT/0/7", Outcome.NOT_REDRIVABLE, "ops-2", "no header");

        List<ILoggingEvent> events = logs.list;
        assertThat(events).hasSize(2);

        ILoggingEvent first = events.get(0);
        assertThat(first.getLevel()).isEqualTo(Level.INFO);
        assertThat(first.getFormattedMessage())
                .startsWith("[redrive]")
                .contains("kind=OUTBOX", "target=outbox/42", "outcome=REDRIVEN", "principal=ops-1", "orderId=O-1");
        assertThat(first.getMDCPropertyMap())
                .containsEntry("redrive.kind", "OUTBOX")
                .containsEntry("redrive.target", "outbox/42")
                .containsEntry("redrive.outcome", "REDRIVEN")
                .containsEntry("principal", "ops-1");

        ILoggingEvent second = events.get(1);
        assertThat(second.getLevel()).isEqualTo(Level.WARN);
        assertThat(second.getFormattedMessage())
                .contains("kind=COMMAND", "target=commands.oms-core.DLT/0/7", "outcome=NOT_REDRIVABLE", "principal=ops-2");

        assertThat(registry.get("oms.admin.redrive").tag("kind", "OUTBOX").tag("outcome", "REDRIVEN").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("oms.admin.redrive").tag("kind", "COMMAND").tag("outcome", "NOT_REDRIVABLE").counter()
                .count()).isEqualTo(1.0);
        assertThat(org.slf4j.MDC.get("redrive.kind")).as("MDC cleared after the line").isNull();
    }
}
