package org.example.oms.service.command;

import java.util.Optional;

import org.example.common.model.cmd.Command;
import org.example.oms.service.OrderEventAppender;
import org.example.oms.service.commandlog.CommandLogWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.support.PersistenceExceptionTranslator;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one place a command is routed to its processor, and its outcome logged (SPEC-0046). Every
 * entry point (REST, the Kafka listener, the scheduled jobs) dispatches here. Which processor handles
 * a command, and which order it names, is its type's entry in the {@link CommandRegistry}
 * (SPEC-0106).
 *
 * <p>The dispatch begins and ends the command's transaction itself, and the processor joins it:
 *
 * <ul>
 *   <li>applied: the command-log row is written in that transaction, so it exists exactly when the
 *       change committed;
 *   <li>refused: the transaction rolls back, and then the row is written on its own;
 *   <li>an exception: the transaction rolls back, the row is written on its own as failed, and the
 *       exception is rethrown for the entry point to answer (REST) or retry and dead-letter (Kafka).
 *       A concurrency failure of the final flush is rethrown as Spring's, see {@link #flush()}. A
 *       task that failed with an exception inside the processor's pipeline arrives here this way
 *       too, as a {@code PipelineFaultException} (SPEC-0134); only a business refusal is a result.
 * </ul>
 *
 * <p>A REFUSED or FAILED row is written only once the command's transaction has ended (SPEC-0137):
 * the order's lock is released by then, and the command never holds two connections. Kafka and the
 * jobs have given their connection back to the pool; a REST request writes the row on the one its
 * open-in-view EntityManager still holds. No row is written when the transaction cannot begin (no
 * connection: it would wait for the pool a second time, SPEC-0136) or when an applied command's
 * commit fails (the change may have committed).
 *
 * <p>A command whose order tree is held behind a dead-lettered command is not routed (SPEC-0149): it is
 * logged as REFUSED and leaves as a {@link KeyHeldException}, from every entry point.
 *
 * <p>A command with a string longer than its column is refused first of all (SPEC-0150), before anything
 * is prepared: see {@link CommandStringLimits}.
 *
 * <p>Before the transaction begins, {@link BeforeTransaction} prepares the command: the reference
 * price of a MARKET create is fetched there, with no connection held (SPEC-0138).
 */
@Service
@Slf4j
public class CommandDispatcher {

    /** The translation Spring applies to repository calls; stateless. */
    private static final PersistenceExceptionTranslator JPA_EXCEPTIONS = new HibernateJpaDialect();

    /** Every dispatched command as JSON, at DEBUG: a logger of its own, switched on by itself (SPEC-0141). */
    private static final Logger payload = LoggerFactory.getLogger("oms.command.payload");

    private final CommandRegistry commandRegistry;
    private final CommandLogWriter commandLog;
    private final EntityManager entityManager;
    /** The command's transaction (REQUIRED: a caller's own transaction would be joined, as before). */
    private final TransactionTemplate transaction;
    /** Work done before the transaction begins, such as fetching a reference price (SPEC-0138). */
    private final BeforeTransaction beforeTransaction;
    /** The order trees held behind a dead-lettered command (SPEC-0149). */
    private final HeldKeys heldKeys;
    /** The lengths the command API's contract allows, for every entry point (SPEC-0150). */
    private final CommandStringLimits limits;
    /** The mapper that reads the command API's request bodies, so a payload line can be posted again. */
    private final JsonMapper jsonMapper;

    public CommandDispatcher(
            CommandRegistry commandRegistry,
            CommandLogWriter commandLog,
            EntityManager entityManager,
            PlatformTransactionManager transactionManager,
            BeforeTransaction beforeTransaction,
            HeldKeys heldKeys,
            CommandStringLimits limits,
            JsonMapper jsonMapper) {
        this.commandRegistry = commandRegistry;
        this.commandLog = commandLog;
        this.entityManager = entityManager;
        this.transaction = new TransactionTemplate(transactionManager);
        this.beforeTransaction = beforeTransaction;
        this.heldKeys = heldKeys;
        this.limits = limits;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Applies the command and logs its one line at INFO or above (SPEC-0141): what became of it, once
     * its transaction has ended. Every line logged meanwhile carries the command's ids in the MDC.
     */
    public CommandDispatch dispatch(Command command, CommandOrigin origin) {
        try (CommandMdc.Scope ids = CommandMdc.open(CommandLogWriter.typeOf(command),
                command.getCommandId(), command.getCorrelationId(), namedOrderId(command))) {
            logPayload(command);
            try {
                CommandDispatch outcome = prepareAndRun(command, origin);
                logOutcome(command, outcome);
                return outcome;
            } catch (RuntimeException e) {
                logFailure(command, e);
                throw e;
            }
        }
    }

    /** The command as the JSON the command API accepts, for replaying it; off by default. */
    private void logPayload(Command command) {
        if (payload.isDebugEnabled()) {
            try {
                payload.debug(jsonMapper.writeValueAsString(command));
            } catch (JacksonException e) {
                // A diagnostic must not fail the command it describes.
                payload.warn("Could not write the payload: {}", e.getMessage());
            }
        }
    }

    private void logOutcome(Command command, CommandDispatch outcome) {
        String type = CommandLogWriter.typeOf(command);
        if (outcome.orderId() != null) {
            CommandMdc.orderId(outcome.orderId());
        }
        switch (outcome) {
            case CommandDispatch.Applied applied -> log.info("{} applied: orderId={} version={} {}",
                    type, applied.orderId(), orDash(applied.eventVersion()), oneLine(applied.facts()));
            case CommandDispatch.Refused refused when refused.isRepeat() -> log.info("{} repeated: orderId={} commandId={} reason={}",
                    type, orderOf(command, refused.orderId()), orDash(refused.commandId()), oneLine(refused.reason()));
            case CommandDispatch.Refused refused -> log.warn("{} refused: orderId={} reason={}",
                    type, orderOf(command, refused.orderId()), oneLine(refused.reason()));
            case CommandDispatch.Unsupported unsupported -> log.warn("{} refused: orderId={} reason={}",
                    type, orderOf(command, unsupported.orderId()), oneLine(unsupported.message()));
        }
    }

    /**
     * A concurrency failure is no fault: the caller retries it, so it is a WARN without a stack trace.
     * Neither is a command held behind a dead-lettered one.
     * Any other exception is an ERROR with it. The entry points do not log either again.
     */
    private void logFailure(Command command, RuntimeException e) {
        String type = CommandLogWriter.typeOf(command);
        String orderId = orderOf(command, null);
        if (e instanceof KeyHeldException held) {
            log.warn("{} held: orderId={} behind={}", type, orderId, held.getHeldBehind());
        } else if (ConcurrencyFailures.isConcurrencyFailure(e)) {
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
            log.warn("{} lost to a concurrent command: orderId={} cause={}: {}",
                    type, orderId, cause.getClass().getSimpleName(), oneLine(cause.getMessage()));
        } else {
            log.error("{} failed: orderId={} cause={}", type, orderId, oneLine(reasonOf(e)), e);
        }
    }

    /**
     * The order in the line of a command that was not applied. A create without an id is known to its
     * sender only by its clOrdId, so its line names that too.
     */
    private String orderOf(Command command, String orderId) {
        String order = orDash(orderId != null ? orderId : namedOrderId(command));
        String clOrdId = CommandFacts.clOrdId(command);
        return clOrdId != null ? order + " clOrdId=" + oneLine(clOrdId) : order;
    }

    /** The order a command names, for the log: also the id a create brings along, which is no order's yet. */
    private String namedOrderId(Command command) {
        String chosen = CommandFacts.chosenOrderId(command);
        return chosen != null ? chosen : orderIdOf(command);
    }

    private static String orDash(Object value) {
        return value != null ? oneLine(value.toString()) : "-";
    }

    /** A database error spans lines, and a reason can quote what a client sent: the outcome is one line. */
    private static String oneLine(String text) {
        return text != null ? CommandMdc.oneLine(text) : "-";
    }

    private CommandDispatch prepareAndRun(Command command, CommandOrigin origin) {
        Optional<String> tooLong = limits.violations(command);
        if (tooLong.isPresent()) {
            return refusedForLength(command, origin, tooLong.get());
        }
        // Where the command came from, for the event it produces (SPEC-0049).
        CommandOrigin outer = CommandContext.bind(origin);
        // Outside calls first, so no connection is held while they wait (SPEC-0138).
        try (BeforeTransaction.Scope prepared = beforeTransaction.prepare(command)) {
            Attempt attempt = runInTransaction(command, origin);
            // The transaction has ended: a REFUSED or FAILED row needs no second connection now.
            return logged(command, origin, attempt);
        } finally {
            CommandContext.restore(outer);
        }
    }

    /**
     * Refuses a command with a string longer than its column (SPEC-0150). Only a command from Kafka gets
     * here with one: REST has answered 400 before. The refusal is the same on every delivery.
     */
    private CommandDispatch refusedForLength(Command command, CommandOrigin origin, String tooLong) {
        String reason = "Validation failed: " + tooLong;
        CommandDispatch refused = new CommandDispatch.Refused(
                orderIdOf(command), reason, false, OrderEventAppender.commandIdOf(command), reason);
        logRefusal(command, origin, refused);
        return refused;
    }

    /** What the command's transaction decided: its outcome, or the exception that ended it. */
    private record Attempt(CommandDispatch outcome, RuntimeException failure) {
    }

    /**
     * Runs the command in its transaction and returns what it decided. A refusal or an exception
     * marks the transaction rollback-only and returns, so the template rolls back quietly: the
     * status is marked here, so the rollback-only a participating processor set globally does not
     * turn the commit into an {@code UnexpectedRollbackException}.
     *
     * <p>An exception from the template itself is rethrown with no attempt to log when the
     * transaction could not begin, or when an applied command's commit failed. When the rollback
     * after a failure fails, the command's own failure is still returned, with the rollback's failure
     * attached. When the rollback after a refusal fails, the refusal is still logged and the rollback's
     * failure thrown, as the transaction proxy did before SPEC-0137.
     */
    private Attempt runInTransaction(Command command, CommandOrigin origin) {
        Attempt[] decided = new Attempt[1];
        try {
            transaction.executeWithoutResult(status -> {
                try {
                    refuseIfHeld(command, origin);
                    CommandDispatch outcome = route(command, origin);
                    if (outcome instanceof CommandDispatch.Applied applied) {
                        commandLog.applied(command, origin, applied.orderId(), applied.eventVersion());
                        // Write everything now, while a failure can still be logged as one: left to
                        // the commit, it would roll back the APPLIED row with the change and leave
                        // no trace.
                        flush();
                    } else {
                        status.setRollbackOnly();
                    }
                    decided[0] = new Attempt(outcome, null);
                } catch (RuntimeException e) {
                    status.setRollbackOnly();
                    decided[0] = new Attempt(null, e);
                }
            });
        } catch (RuntimeException e) {
            Attempt attempt = decided[0];
            if (attempt == null || attempt.outcome() instanceof CommandDispatch.Applied) {
                throw e;
            }
            if (attempt.failure() != null) {
                attempt.failure().addSuppressed(e);
                return attempt;
            }
            logRefusal(command, origin, attempt.outcome());
            throw e;
        }
        return decided[0];
    }

    /** Writes the REFUSED or FAILED row of an attempt whose transaction has ended, and answers it. */
    private CommandDispatch logged(Command command, CommandOrigin origin, Attempt attempt) {
        if (attempt.failure() instanceof KeyHeldException held) {
            commandLog.refused(command, origin, held.getOrderId(), held.reason());
            throw held;
        }
        if (attempt.failure() != null) {
            commandLog.failed(command, origin, orderIdOf(command), reasonOf(attempt.failure()));
            throw attempt.failure();
        }
        logRefusal(command, origin, attempt.outcome());
        return attempt.outcome();
    }

    /** Writes the REFUSED row of a refused or unsupported command; an applied one was logged in its transaction. */
    private void logRefusal(Command command, CommandOrigin origin, CommandDispatch outcome) {
        switch (outcome) {
            case CommandDispatch.Applied applied -> {
                // Logged in the command's transaction.
            }
            case CommandDispatch.Refused refused -> commandLog.refused(command, origin, refused.orderId(), refused.reason());
            case CommandDispatch.Unsupported unsupported ->
                    commandLog.refused(command, origin, unsupported.orderId(), unsupported.message());
        }
    }

    /**
     * Writes the command's pending changes. A concurrency failure that only shows here is thrown as
     * Spring's {@link ConcurrencyFailureException}, as a repository would throw it (SPEC-0136): a
     * lock timeout or deadlock on a deferred insert, for instance a fill's projection row while the
     * projection is being rebuilt, or an optimistic conflict. The injected EntityManager translates
     * nothing, and the entry points know a concurrency failure only by that type: Kafka retries it
     * without a dead letter, REST answers 409 retryable. Any other failure is rethrown as it is.
     */
    private void flush() {
        try {
            entityManager.flush();
        } catch (RuntimeException e) {
            if (JPA_EXCEPTIONS.translateExceptionIfPossible(e) instanceof ConcurrencyFailureException concurrency) {
                throw concurrency;
            }
            throw e;
        }
    }

    /**
     * Throws when an earlier command of the order's tree is a dead letter (SPEC-0149): applied now, this
     * one would run ahead of it. An exception, not a refusal: the listener must not acknowledge it.
     */
    private void refuseIfHeld(Command command, CommandOrigin origin) {
        String orderId = orderIdOf(command);
        heldKeys.heldBehind(orderId, origin).ifPresent(position -> {
            throw new KeyHeldException(orderId, position);
        });
    }

    private CommandDispatch route(Command command, CommandOrigin origin) {
        return commandRegistry.find(command)
                .map(type -> type.handle(command, origin))
                .orElseGet(() -> unsupported(command));
    }

    private CommandDispatch unsupported(Command command) {
        String type = CommandLogWriter.typeOf(command);
        return new CommandDispatch.Unsupported(orderIdOf(command), type, "Command type not yet implemented: " + type);
    }

    /** The order a command names, before any processor ran; null for a create, which has none yet. */
    private String orderIdOf(Command command) {
        return commandRegistry.orderIdOf(command);
    }

    private static String reasonOf(Throwable e) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
        String message = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
        String own = e.getMessage();
        if (cause == e || own == null) {
            return message;
        }
        // A wrapper that already quotes its cause (PipelineFaultException) says it once.
        return own.contains(message) ? own : own + ": " + message;
    }
}
