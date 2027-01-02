package org.omslab.core.service;

import org.omslab.common.orchestration.TaskOrchestrator.PipelineResult;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Helpers for the command processors that run a task pipeline.
 *
 * <p>A failed task result means one of two things (SPEC-0134):
 *
 * <ul>
 *   <li>a <b>refusal</b>: the task returned {@code TaskResult.failed(name, message)}, or failed with a
 *       {@link DuplicateCommandException}. The command broke a business rule; the processor answers
 *       it with an unsuccessful result;
 *   <li>a <b>fault</b>: the task failed with any other exception. The processor throws it on, so the
 *       entry point answers 500 (REST) or retries and dead-letters the record (Kafka).
 * </ul>
 */
public final class PipelineResults {

    private PipelineResults() {}

    /**
     * What every processor does first with a pipeline that did not succeed: marks the command's
     * transaction rollback-only, so nothing an earlier task wrote is committed, then throws a
     * concurrency failure or a fault on. Returns only for a refusal.
     *
     * @throws ConcurrencyFailureException as {@link #rethrowConcurrencyFailure} does
     * @throws PipelineFaultException for the first task that failed with any other exception that is
     *     not a duplicate command
     */
    public static void rollBackAndRethrowFault(PipelineResult result) {
        markRollbackOnly();
        rethrowConcurrencyFailure(result);
        rethrowFault(result);
    }

    /**
     * Whether a failed pipeline refused its command as a duplicate (SPEC-0046): either the dedup
     * lookup marked the context, or the unique {@code (order_id, command_id)} caught a race the
     * lookup could not see, which the appender raises as {@link DuplicateCommandException} and a
     * task may wrap.
     */
    public static boolean isDuplicate(PipelineResult result, OrderTaskContext context) {
        if (context != null && context.isDuplicateCommand()) {
            return true;
        }
        for (TaskResult taskResult : result.getTaskResults()) {
            if (causeOf(taskResult, DuplicateCommandException.class) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * The refused result of a command on the order {@code orderId}, once {@link #rollBackAndRethrowFault}
     * has returned: whether it is a repeat or a conflict, and why it was refused. Processors add what
     * is their own.
     */
    public static ProcessorResult.ProcessorResultBuilder refused(
            PipelineResult result, OrderTaskContext context, String orderId, String fallback) {
        RepeatConflict conflict = conflict(result, context, orderId);
        return ProcessorResult.builder()
                .success(false)
                .orderId(orderId)
                .conflict(conflict)
                .duplicate(conflict == null && isDuplicate(result, context))
                .alreadyApplied(context.isAlreadyApplied())
                .errorMessage(conflict != null ? conflict.reason() : refusalReason(result, context, fallback));
    }

    /**
     * The id the command reuses with other content, or null (SPEC-0205): marked by a dedup lookup, or
     * found by the unique {@code (order_id, command_id)} on <em>another</em> order than the one the command
     * names, whose event the command would have added too. There is nothing to compare then: a command
     * that was applied has its id on the order it names, and the lookup there found none.
     */
    private static RepeatConflict conflict(PipelineResult result, OrderTaskContext context, String orderId) {
        if (context.getConflict() != null) {
            return context.getConflict();
        }
        for (TaskResult taskResult : result.getTaskResults()) {
            DuplicateCommandException duplicate = causeOf(taskResult, DuplicateCommandException.class);
            if (duplicate != null && !duplicate.getOrderId().equals(orderId)) {
                return RepeatConflict.onAnotherOrder(duplicate.getCommandId(), duplicate.getOrderId());
            }
        }
        return null;
    }

    /**
     * Why a failed pipeline refused its command: the reason a task marked on the context, or, for a
     * duplicate the unique constraint caught, the duplicate's own message rather than the generic
     * failure of the task that hit it; else the first failed task's message.
     */
    public static String refusalReason(PipelineResult result, OrderTaskContext context, String fallback) {
        if (context != null && context.getErrorMessage() != null) {
            return context.getErrorMessage();
        }
        for (TaskResult taskResult : result.getTaskResults()) {
            DuplicateCommandException duplicate = causeOf(taskResult, DuplicateCommandException.class);
            if (duplicate != null) {
                return duplicate.getMessage();
            }
        }
        return result.getTaskResults().stream()
                .filter(TaskResult::isFailed)
                .map(TaskResult::getMessage)
                .findFirst()
                .orElse(fallback);
    }

    /**
     * Rethrows a concurrency failure that a task failed with, wherever it sits in the task's cause
     * chain (a task may wrap its failure in {@code TaskExecutionException}).
     *
     * <p>Any Spring {@link ConcurrencyFailureException} counts: an optimistic conflict (another command
     * appended the order's next version first) and a lock failure or deadlock with another command.
     * It is not a business refusal; retrying the command can succeed. Thrown, it rolls the command
     * back and makes the caller retry (Kafka) or answer 409 (REST). Returned as a failed result, a
     * Kafka command would be acknowledged and lost. Since SPEC-0027 these surface inside the
     * pipeline, where the event is appended and flushed.
     */
    public static void rethrowConcurrencyFailure(PipelineResult result) {
        for (TaskResult taskResult : result.getTaskResults()) {
            if (!taskResult.isFailed()) {
                continue;
            }
            ConcurrencyFailureException failure = causeOf(taskResult, ConcurrencyFailureException.class);
            if (failure != null) {
                throw failure;
            }
        }
    }

    /**
     * Throws the first fault of a failed pipeline: a failed task result that carries an exception
     * with no {@link DuplicateCommandException} in its cause chain (SPEC-0134). The exception is
     * kept as the cause, so the Kafka error policy classifies it as it would the original.
     */
    static void rethrowFault(PipelineResult result) {
        for (TaskResult taskResult : result.getTaskResults()) {
            if (!taskResult.isFailed()) {
                continue;
            }
            Exception failure = taskResult.getException().orElse(null);
            if (failure != null && causeOf(taskResult, DuplicateCommandException.class) == null) {
                throw new PipelineFaultException(result.getPipelineName(), taskResult.getTaskName(), failure);
            }
        }
    }

    /** The first exception of this type in the cause chain of what the task failed with, or null. */
    private static <E extends Throwable> E causeOf(TaskResult taskResult, Class<E> type) {
        for (Throwable cause = taskResult.getException().orElse(null); cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return type.cast(cause);
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return null;
    }

    /** Rolls back whatever earlier tasks wrote; outside a transaction (a unit test) there is nothing to mark. */
    private static void markRollbackOnly() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        }
    }
}
