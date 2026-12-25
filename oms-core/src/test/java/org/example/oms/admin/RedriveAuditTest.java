package org.example.oms.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.example.oms.admin.RedriveAudit.Kind;
import org.example.oms.admin.RedriveAudit.Outcome;
import org.example.oms.model.CommandLogEntry;
import org.example.oms.model.CommandOutcome;
import org.example.oms.model.CommandSource;
import org.example.oms.repository.CommandLogRepository;
import org.example.oms.service.commandlog.CommandLogWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0099 AC-7: one audit line and one counter increment per redrive call; SPEC-0146: and one row in
 * the command log, whose loss changes neither.
 */
class RedriveAuditTest {

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(RedriveAudit.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CommandLogRepository repository = mock(CommandLogRepository.class);
    private final RedriveAudit audit = new RedriveAudit(registry, writer(repository));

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
        audit.record(Kind.OUTBOX, "outbox/42", Outcome.REDRIVEN, "ops-1", "orderId=O-1", "O-1");
        audit.record(Kind.COMMAND, "commands.oms-core.DLT/0/7", Outcome.NOT_REDRIVABLE, "ops-2", "no header", null);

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

    /** SPEC-0146 AC-6 */
    @Test
    void aCommandRedriveWritesARow() {
        audit.record(Kind.COMMAND, "commands.oms-core.DLT/0/42", Outcome.REDRIVEN, "ops-1", "written to commands/0/1234 key=O-1", null);

        CommandLogEntry row = written();
        assertThat(row.getSource()).isEqualTo(CommandSource.REDRIVE);
        assertThat(row.getType()).isEqualTo("CommandRedrive");
        assertThat(row.getPrincipal()).isEqualTo("ops-1");
        assertThat(row.getOutcome()).isEqualTo(CommandOutcome.APPLIED);
        assertThat(row.getOrderId()).isNull();
        assertThat(row.getReason()).isEqualTo("REDRIVEN commands.oms-core.DLT/0/42: written to commands/0/1234 key=O-1");
        assertThat(JsonMapper.shared().readTree(row.getPayload())).isEqualTo(JsonMapper.shared().readTree(
                "{\"kind\":\"COMMAND\",\"target\":\"commands.oms-core.DLT/0/42\",\"result\":\"REDRIVEN\","
                        + "\"detail\":\"written to commands/0/1234 key=O-1\"}"));
    }

    /** SPEC-0146 AC-7: every outcome leaves a row, with the redrive's own word for it. */
    @ParameterizedTest
    @CsvSource({"REDRIVEN,APPLIED", "NOT_FOUND,REFUSED", "NOT_PARKED,REFUSED", "NOT_REDRIVABLE,REFUSED",
            "UNAVAILABLE,FAILED", "ERROR,FAILED"})
    void aRefusedRedriveWritesARow(Outcome outcome, CommandOutcome logged) {
        audit.record(Kind.OUTBOX, "outbox/7", outcome, "ops-1", "", null);

        CommandLogEntry row = written();
        assertThat(row.getType()).isEqualTo("OutboxRedrive");
        assertThat(row.getOutcome()).isEqualTo(logged);
        assertThat(row.getReason()).isEqualTo(outcome + " outbox/7");
        assertThat(JsonMapper.shared().readTree(row.getPayload()).path("result").asString()).isEqualTo(outcome.name());
    }

    /** SPEC-0146 AC-9, for a redrive. */
    @Test
    void aFailingRowKeepsTheLineAndTheCounter() {
        when(repository.save(any())).thenThrow(new DataAccessResourceFailureException("down"));

        audit.record(Kind.OUTBOX, "outbox/7", Outcome.REDRIVEN, "ops-1", "", "O-1");

        assertThat(logs.list).hasSize(1);
        assertThat(registry.get("oms.admin.redrive").tag("outcome", "REDRIVEN").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("oms.command_log.write_failures").counter().count()).isEqualTo(1.0);
    }

    private CommandLogEntry written() {
        ArgumentCaptor<CommandLogEntry> row = ArgumentCaptor.forClass(CommandLogEntry.class);
        verify(repository).save(row.capture());
        return row.getValue();
    }

    private CommandLogWriter writer(CommandLogRepository rows) {
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new CommandLogWriter(rows, transactions, registry, JsonMapper.shared());
    }
}
