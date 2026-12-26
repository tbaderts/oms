package org.example.oms.service.commandlog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Map;

import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.OrderCancelRequestCmd;
import org.example.common.model.cmd.OrderRejectCmd;
import org.example.oms.model.CommandLogEntry;
import org.example.oms.model.CommandOutcome;
import org.example.oms.model.CommandSource;
import org.example.oms.repository.CommandLogRepository;
import org.example.oms.service.command.CommandOrigin;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** SPEC-0146: what a command-log row keeps of a command that was not applied, and of a redrive. */
class CommandLogWriterTest {

    private static final CommandOrigin ORIGIN = CommandOrigin.rest("trader-1", Instant.parse("2026-12-25T09:00:00Z"));
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final CommandLogRepository repository = mock(CommandLogRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void anOversizedPayloadIsNotStored() {
        writer(JSON).refused(reject("x".repeat(32_768)), ORIGIN, "O-1", "not allowed");

        CommandLogEntry entry = written();
        assertThat(entry.getPayload()).isNull();
        assertThat(entry.getReason()).matches("not allowed \\(payload of 32\\d{3} characters not stored\\)");
        assertThat(entry.getOutcome()).isEqualTo(CommandOutcome.REFUSED);
    }

    /** The limit is on the JSON, and is inclusive. */
    @Test
    void aPayloadOfExactlyTheLimitIsStored() {
        int around = JSON.writeValueAsString(reject("")).length();

        writer(JSON).refused(reject("x".repeat(32_768 - around)), ORIGIN, "O-1", "not allowed");

        CommandLogEntry entry = written();
        assertThat(entry.getPayload()).hasSize(32_768);
        assertThat(entry.getReason()).isEqualTo("not allowed");
    }

    /** A text that only spells the escape is no NUL. */
    @Test
    void aTextThatSpellsTheEscapeIsStored() {
        writer(JSON).refused(reject("a\\u0000b"), ORIGIN, "O-1", "not allowed");

        assertThat(JSON.readValue(written().getPayload(), Command.class)).isEqualTo(reject("a\\u0000b"));
    }

    /** The reason is cut, never the note that the payload is missing. */
    @Test
    void theNoteSurvivesALongReason() {
        writer(JSON).failed(reject("x".repeat(40_000)), ORIGIN, "O-1", "r".repeat(2_000));

        assertThat(written().getReason()).hasSize(CommandLogEntry.MAX_REASON_LENGTH)
                .startsWith("rrr").endsWith(" characters not stored)");
    }

    /** A command that cannot be written as JSON still leaves its row, and the answer is not changed. */
    @Test
    void anUnwritablePayloadStillLeavesARow() {
        ObjectMapper broken = mock(ObjectMapper.class);
        when(broken.writeValueAsString(any())).thenThrow(new IllegalStateException("cannot write"));

        writer(broken).refused(cancel(), ORIGIN, "O-1", null);

        CommandLogEntry entry = written();
        assertThat(entry.getPayload()).isNull();
        assertThat(entry.getReason()).contains("payload").endsWith("not stored)");
    }

    /** SPEC-0150: the row of a command refused for a long id must not fail on that id. */
    @Test
    void overLongIdsAreCutToTheirColumns() {
        OrderCancelRequestCmd command = new OrderCancelRequestCmd()
                .type("T".repeat(100)).commandId("C".repeat(300)).orderId("O".repeat(300));

        writer(JSON).refused(command, CommandOrigin.rest("p".repeat(300), Instant.now()), "O".repeat(300), "too long");

        CommandLogEntry entry = written();
        assertThat(entry.getCommandId()).isEqualTo("C".repeat(255));
        assertThat(entry.getOrderId()).isEqualTo("O".repeat(255));
        assertThat(entry.getPrincipal()).isEqualTo("p".repeat(255));
        assertThat(entry.getType()).isEqualTo("T".repeat(64));
    }

    @Test
    void aForbiddenCommandIsWrittenWithItsPayload() {
        writer(JSON).forbidden(cancel(), ORIGIN, "O-1", "requires one of the roles [oms-venue]");

        CommandLogEntry entry = written();
        assertThat(entry.getOutcome()).isEqualTo(CommandOutcome.FORBIDDEN);
        assertThat(entry.getPrincipal()).isEqualTo("trader-1");
        assertThat(entry.getCommandId()).isEqualTo("C-1");
        assertThat(entry.getReason()).isEqualTo("requires one of the roles [oms-venue]");
        assertThat(JSON.readValue(entry.getPayload(), Command.class)).isEqualTo(cancel());
    }

    @Test
    void anAppliedCommandHasNoPayload() {
        writer(JSON).applied(cancel(), ORIGIN, "O-1", 3L);

        assertThat(written().getPayload()).isNull();
    }

    @Test
    void aFailingRedriveRowIsCountedAndNotThrown() {
        when(repository.save(any())).thenThrow(new DataAccessResourceFailureException("down"));

        writer(JSON).redrive("OutboxRedrive", CommandOutcome.APPLIED, "REDRIVEN outbox/1", Map.of("target", "outbox/1"), "ops-1", "O-1");

        assertThat(registry.get("oms.command_log.write_failures").counter().count()).isEqualTo(1.0);
    }

    @Test
    void aRedriveRowHasNoCommand() {
        writer(JSON).redrive("OutboxRedrive", CommandOutcome.APPLIED, "REDRIVEN outbox/1", Map.of("target", "outbox/1"), "ops-1", "O-1");

        CommandLogEntry entry = written();
        assertThat(entry.getSource()).isEqualTo(CommandSource.REDRIVE);
        assertThat(entry.getReason()).isEqualTo("REDRIVEN outbox/1");
        assertThat(entry.getOrderId()).isEqualTo("O-1");
        assertThat(entry.getCommandId()).isNull();
        assertThat(entry.getEventVersion()).isNull();
        assertThat(entry.getReceivedAt()).isNotNull();
        assertThat(entry.getLoggedAt()).isNotNull();
    }

    private static OrderCancelRequestCmd cancel() {
        return new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("C-1").orderId("O-1");
    }

    private static OrderRejectCmd reject(String text) {
        return new OrderRejectCmd().type("OrderRejectCmd").commandId("C-1").orderId("O-1").text(text);
    }

    private CommandLogWriter writer(ObjectMapper objectMapper) {
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new CommandLogWriter(repository, transactions, registry, objectMapper);
    }

    private CommandLogEntry written() {
        ArgumentCaptor<CommandLogEntry> entry = ArgumentCaptor.forClass(CommandLogEntry.class);
        verify(repository).save(entry.capture());
        return entry.getValue();
    }
}
