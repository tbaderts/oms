package org.example.oms.service.command;

import org.example.common.model.cmd.Command;
import org.example.oms.service.commandlog.CommandLogWriter;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.support.PersistenceExceptionTranslator;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * The one place a command is routed to its processor, and its outcome logged (SPEC-0046). Every
 * entry point (REST, the Kafka listener, the scheduled jobs) dispatches here. Which processor handles
 * a command, and which order it names, is its type's entry in the {@link CommandRegistry}
 * (SPEC-0106).
 *
 * <p>The dispatch opens the command's transaction, which the processor joins:
 *
 * <ul>
 *   <li>applied: the command-log row is written in that transaction, so it exists exactly when the
 *       change committed;
 *   <li>refused: the transaction rolls back, and the row is written on its own. This method marks
 *       its own transaction rollback-only too, so the commit rolls back quietly rather than failing
 *       on the rollback-only the processor set;
 *   <li>an exception: the row is written on its own as failed, and the exception is rethrown for the
 *       entry point to answer (REST) or retry and dead-letter (Kafka). A concurrency failure of the
 *       final flush is rethrown as Spring's, see {@link #flush()}. A task that failed with an
 *       exception inside the processor's pipeline arrives here this way too, as a
 *       {@code PipelineFaultException} (SPEC-0134); only a business refusal is a result.
 * </ul>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class CommandDispatcher {

    /** The translation Spring applies to repository calls; stateless. */
    private static final PersistenceExceptionTranslator JPA_EXCEPTIONS = new HibernateJpaDialect();

    private final CommandRegistry commandRegistry;
    private final CommandLogWriter commandLog;
    private final EntityManager entityManager;

    @Transactional
    public CommandDispatch dispatch(Command command, CommandOrigin origin) {
        // Where the command came from, for the event it produces (SPEC-0049).
        CommandOrigin outer = CommandContext.bind(origin);
        try {
            return dispatchBound(command, origin);
        } finally {
            CommandContext.restore(outer);
        }
    }

    private CommandDispatch dispatchBound(Command command, CommandOrigin origin) {
        CommandDispatch outcome;
        try {
            outcome = route(command, origin);
            if (outcome instanceof CommandDispatch.Applied applied) {
                commandLog.applied(command, origin, applied.orderId(), applied.eventVersion());
                // Write everything now, while a failure can still be logged as one: left to the
                // commit, it would roll back the APPLIED row with the change and leave no trace.
                flush();
            }
        } catch (RuntimeException e) {
            commandLog.failed(command, origin, orderIdOf(command), reasonOf(e));
            throw e;
        }

        switch (outcome) {
            case CommandDispatch.Applied applied -> {
                // Logged above, in the command's transaction.
            }
            case CommandDispatch.Refused refused -> {
                markRollbackOnly();
                commandLog.refused(command, origin, refused.orderId(), refused.reason());
            }
            case CommandDispatch.Unsupported unsupported -> {
                markRollbackOnly();
                commandLog.refused(command, origin, unsupported.orderId(), unsupported.message());
            }
        }
        return outcome;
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

    private CommandDispatch route(Command command, CommandOrigin origin) {
        return commandRegistry.find(command)
                .map(type -> type.handle(command, origin))
                .orElseGet(() -> unsupported(command));
    }

    private CommandDispatch unsupported(Command command) {
        String type = CommandLogWriter.typeOf(command);
        log.warn("Unsupported command type: {}", type);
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

    private static void markRollbackOnly() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        }
    }
}
