package org.example.oms.service.commandlog;

import java.time.Instant;
import java.util.Map;
import java.util.regex.Pattern;

import org.example.common.model.cmd.Command;
import org.example.oms.model.CommandLogEntry;
import org.example.oms.model.CommandOutcome;
import org.example.oms.model.CommandSource;
import org.example.oms.repository.CommandLogRepository;
import org.example.oms.service.OrderEventAppender;
import org.example.oms.service.command.CommandOrigin;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * Writes the command log (SPEC-0046).
 *
 * <p>An applied command is logged in its own transaction, so the row exists exactly when the change
 * committed. A refused or failed command is logged in a new transaction, because the command's
 * transaction rolls back. {@code CommandDispatcher} calls these after that transaction has ended, so
 * the write needs no second connection and the order is no longer locked (SPEC-0137); the
 * {@code REQUIRES_NEW} only matters for a caller that dispatches inside a transaction of its own.
 * Losing one of those audit rows must not turn the command's answer into another one, so a failure
 * to write them is logged and counted, never thrown.
 *
 * <p>A row of a command that was not applied keeps the command as its payload, because no event does
 * (SPEC-0146). The same holds for a command refused for a missing role, and an operator's redrive call
 * is written as a row of its own.
 */
@Component
@Slf4j
public class CommandLogWriter {

    static final String WRITE_FAILURES = "oms.command_log.write_failures";

    /** The longest payload stored, in characters of JSON: the row is written where a second failure helps nobody. */
    static final int MAX_PAYLOAD_LENGTH = 32_768;

    /** A NUL as JSON escapes it, which PostgreSQL's jsonb refuses; not a text that spells the escape. */
    private static final Pattern ESCAPED_NUL = Pattern.compile("(?<!\\\\)(?:\\\\\\\\)*\\\\u0000");

    private final CommandLogRepository repository;
    private final TransactionTemplate ownTransaction;
    private final Counter writeFailures;
    private final ObjectMapper objectMapper;

    public CommandLogWriter(
            CommandLogRepository repository, PlatformTransactionManager transactionManager, MeterRegistry meterRegistry,
            ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.repository = repository;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.writeFailures = Counter.builder(WRITE_FAILURES)
                .description("Command log rows of refused, forbidden or failed commands, or of redrives, that could not be written")
                .register(meterRegistry);
    }

    /** Logs an applied command, in the command's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void applied(Command command, CommandOrigin origin, String orderId, Long eventVersion) {
        repository.save(entry(command, origin, orderId, CommandOutcome.APPLIED, null, eventVersion));
    }

    /** Logs a refused command in a transaction of its own; never throws. */
    public void refused(Command command, CommandOrigin origin, String orderId, String reason) {
        writeOnItsOwn(entry(command, origin, orderId, CommandOutcome.REFUSED, reason, null));
    }

    /** Logs a failed command in a transaction of its own; never throws. */
    public void failed(Command command, CommandOrigin origin, String orderId, String reason) {
        writeOnItsOwn(entry(command, origin, orderId, CommandOutcome.FAILED, reason, null));
    }

    /** Logs a command refused for a missing role, in a transaction of its own; never throws (SPEC-0146). */
    public void forbidden(Command command, CommandOrigin origin, String orderId, String reason) {
        writeOnItsOwn(entry(command, origin, orderId, CommandOutcome.FORBIDDEN, reason, null));
    }

    /**
     * Logs an operator's redrive call in a transaction of its own; never throws (SPEC-0146).
     *
     * @param type the kind of redrive, as the row's type
     * @param call what was redriven and how it ended, as the row's payload
     * @param orderId the order the message is about; null when it is not known
     */
    public void redrive(
            String type, CommandOutcome outcome, String reason, Map<String, String> call, String principal, String orderId) {
        Payload payload = payloadOf(call);
        Instant now = Instant.now();
        writeOnItsOwn(CommandLogEntry.builder()
                .type(type)
                .orderId(storable(orderId))
                .receivedAt(now)
                .source(CommandSource.REDRIVE)
                .principal(storable(principal))
                .outcome(outcome)
                .reason(reason(reason, payload))
                .payload(payload.json())
                .loggedAt(now)
                .build());
    }

    private void writeOnItsOwn(CommandLogEntry entry) {
        try {
            ownTransaction.executeWithoutResult(status -> repository.save(entry));
        } catch (RuntimeException e) {
            writeFailures.increment();
            log.error(
                    "Could not log {} {} for order {} (commandId {})",
                    entry.getOutcome(),
                    entry.getType(),
                    entry.getOrderId(),
                    entry.getCommandId(),
                    e);
        }
    }

    private CommandLogEntry entry(
            Command command, CommandOrigin origin, String orderId, CommandOutcome outcome, String reason, Long eventVersion) {
        // An applied command is in its event (order_events.transaction).
        Payload payload = outcome == CommandOutcome.APPLIED ? Payload.NONE : payloadOf(command);
        return CommandLogEntry.builder()
                .commandId(storable(OrderEventAppender.commandIdOf(command)))
                .type(storable(typeOf(command), CommandLogEntry.MAX_TYPE_LENGTH))
                .orderId(storable(orderId))
                .receivedAt(origin.receivedAt() != null ? origin.receivedAt() : Instant.now())
                .source(origin.source())
                .principal(storable(origin.principal()))
                .outcome(outcome)
                .reason(reason(reason, payload))
                .payload(payload.json())
                .eventVersion(eventVersion)
                .loggedAt(Instant.now())
                .build();
    }

    /** The command's declared type, or its class name when it was built without one. */
    public static String typeOf(Command command) {
        if (command == null) {
            return "unknown";
        }
        String type = command.getType();
        return type != null && !type.isBlank() ? type : command.getClass().getSimpleName();
    }

    /** The JSON to store, or none and the note that says so. */
    private record Payload(String json, String note) {
        static final Payload NONE = new Payload(null, "");
    }

    /** The JSON of what was sent; none when it is too long, or cannot be written or stored. */
    private Payload payloadOf(Object sent) {
        if (sent == null) {
            return Payload.NONE;
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(sent);
        } catch (RuntimeException e) {
            log.warn("Could not write the payload of a {} for the command log", sent.getClass().getSimpleName(), e);
            return new Payload(null, " (payload not stored)");
        }
        if (json.length() > MAX_PAYLOAD_LENGTH) {
            return new Payload(null, " (payload of " + json.length() + " characters not stored)");
        }
        if (ESCAPED_NUL.matcher(json).find()) {
            return new Payload(null, " (payload with a NUL character not stored)");
        }
        return new Payload(json, "");
    }

    private static String storable(String id) {
        return storable(id, CommandLogEntry.MAX_ID_LENGTH);
    }

    /**
     * An id as its column can hold it: cut to the width, control characters replaced by {@code _}. A
     * sender must not be able to lose its own row, or to forge a line in the log, with the id it sends.
     */
    private static String storable(String id, int width) {
        if (id == null) {
            return null;
        }
        String cut = id.length() <= width ? id : id.substring(0, width);
        return cut.replaceAll("\\p{Cntrl}", "_");
    }

    /** The reason, cut to the column's width, with the payload's note kept whole. */
    private static String reason(String reason, Payload payload) {
        // PostgreSQL holds every character but NUL.
        reason = reason == null ? null : reason.replace('\0', '_');
        if (reason == null) {
            return payload.note().isEmpty() ? null : payload.note().strip();
        }
        int room = CommandLogEntry.MAX_REASON_LENGTH - payload.note().length();
        return (reason.length() <= room ? reason : reason.substring(0, room)) + payload.note();
    }
}
