package org.omslab.core.service.lifecycle.tasks;

import static org.omslab.core.service.OrderEventAppender.commandIdOf;

import java.util.Optional;

import org.omslab.common.model.Execution;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.orchestration.Task;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.service.RepeatConflict;
import org.omslab.core.service.command.CommandContent;
import org.omslab.core.service.execution.tasks.DeduplicateExecutionTask;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Refuses a lifecycle command the order has already applied, identified by its commandId.
 *
 * <p>State preconditions catch most duplicates, but not a replay. After a cancel request and a
 * cancel reject the order is LIVE again with cancel state REJ, so a redelivered cancel request
 * satisfies its precondition once more. Kafka produces exactly that sequence when a consumer dies
 * before committing. The commandId is what tells a replay apart from a genuinely new request.
 *
 * <p>The order's own event log is the record of applied commands: each event stores its command's
 * commandId in {@code order_events.command_id}, unique per order, so the check is one indexed
 * lookup, needs no table of its own and cannot drift from what was applied. A commandId identifies
 * one command, so any command reusing it is refused. A command without a commandId is not checked; its
 * state precondition still applies.
 *
 * <p>The same content is a repeat. Other content is a conflict (SPEC-0205): the command was never
 * applied, and its sender must not be told that it was. For a fill the stored execution decides: one that
 * is stored is a repeat, whichever command brought it, and one that is not is never a repeat.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class DeduplicateCommandTask implements Task<OrderTaskContext> {

    private final OrderEventRepository orderEventRepository;
    private final CommandContent commandContent;
    private final ExecutionRepository executionRepository;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Command command = context.getCommand();
        String commandId = commandIdOf(command);
        if (commandId == null) {
            return TaskResult.success(getName(), "No commandId; relying on state preconditions");
        }

        String orderId = context.getOrder().getOrderId();
        Optional<String> applied = orderEventRepository.findCommandJson(orderId, commandId);
        if (applied.isPresent()) {
            Optional<String> difference = commandContent.difference(applied.get(), command);
            Execution fill = context.getExecution(); // set here for a command that reports a fill, null for any other
            boolean stored = fill != null && isStored(fill);
            if (stored && difference.isPresent()) {
                String message = "Fill already applied under another commandId than " + commandId + ": orderId="
                        + orderId + ", execId=" + fill.getExecId();
                context.markAlreadyApplied(message);
                log.debug("Fill refused as a repeat: {}", message);
                return TaskResult.failed(getName(), message);
            }
            if (fill != null && !stored && difference.isEmpty()) {
                // The stored command could not be read. The executions show that this fill was never applied.
                difference = Optional.of("the order has no fill " + fill.getExecId() + " with this quantity and price");
            }
            if (difference.isPresent()) {
                RepeatConflict conflict =
                        RepeatConflict.ofContent(RepeatConflict.COMMAND_ID, commandId, orderId, difference.get());
                context.markConflict(conflict);
                return TaskResult.failed(getName(), conflict.reason());
            }
            String message = "Duplicate command " + commandId + " for order " + orderId;
            context.markDuplicate(message);
            log.debug("Command refused as a duplicate: {}", message);
            return TaskResult.failed(getName(), message);
        }

        return TaskResult.success(getName(), "Command " + commandId + " not yet applied");
    }

    private boolean isStored(Execution fill) {
        return executionRepository.findByOrderIdAndExecId(fill.getOrderId(), fill.getExecId())
                .filter(applied -> DeduplicateExecutionTask.isSameFill(applied, fill))
                .isPresent();
    }
}
