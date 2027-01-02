package org.omslab.core.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.orchestration.TaskContext;
import org.omslab.core.service.RepeatConflict;
import org.omslab.core.service.lifecycle.LifecycleAction;

import lombok.Getter;
import lombok.Setter;

/**
 * Domain-specific task context for order processing operations. Extends {@link TaskContext} to
 * provide type-safe access to order-related state throughout the task pipeline.
 *
 * <p>This context carries the order being processed and additional metadata needed by various tasks
 * in the order creation pipeline.
 */
@Getter
@Setter
public class OrderTaskContext extends TaskContext {

    /** The order being processed. */
    private Order order;

    /** The execution being processed (for execution reports). */
    private Execution execution;

    /** The target state for the order (e.g., UNACK, LIVE). */
    private State targetState;

    /** The command that triggered this processing. */
    private Command command;

    /**
     * When the triggering command crossed the OMS boundary.
     *
     * <p>Captured by the controller or the Kafka listener and carried down, rather than read from
     * the clock inside a task — by then the latency being measured has already been incurred.
     */
    private Instant receivedTime;

    /** Error message if validation or processing fails. */
    private String errorMessage;

    /** Flag indicating whether validation passed. */
    private boolean validationPassed;

    /** The generated order ID (before persistence). */
    private String generatedOrderId;

    /** Calculated cumulative quantity from execution processing. */
    private BigDecimal calculatedCumQty;

    /** Calculated leaves quantity from execution processing. */
    private BigDecimal calculatedLeavesQty;

    /** Calculated average price of the order's fills, including this one (SPEC-0041). */
    private BigDecimal calculatedAvgPx;

    /** Calculated running notional of the order's fills, including this one (SPEC-0143). */
    private BigDecimal calculatedNotional;

    /** The new order state determined by execution processing. */
    private State newOrderState;

    /**
     * The event to record for this change. Unset means the pipeline creates an order, so the
     * publish task falls back to {@link Event#NEW_ORDER}.
     */
    private Event event;

    /** The lifecycle action (reject, cancel, cancel request, cancel reject) being applied. */
    private LifecycleAction lifecycleAction;

    /** Whether the command was refused because the order already applied its commandId (SPEC-0046). */
    private boolean duplicateCommand;

    /** Whether the fill was refused because its {@code (orderId, execId)} is already stored (SPEC-0135). */
    private boolean alreadyApplied;

    /** The id this command reuses with other content, when it was refused for that (SPEC-0205); null otherwise. */
    private RepeatConflict conflict;

    public OrderTaskContext() {
        super();
        this.validationPassed = true;
    }

    /**
     * Creates a context with an initial order.
     *
     * @param order the order to process
     */
    public OrderTaskContext(Order order) {
        super();
        this.order = order;
        this.validationPassed = true;
    }

    /**
     * Marks the context as having a validation failure.
     *
     * @param errorMessage the validation error message
     */
    public void markValidationFailed(String errorMessage) {
        this.validationPassed = false;
        this.errorMessage = errorMessage;
    }

    /**
     * Marks the command as a duplicate: its commandId was already applied to the order (SPEC-0046).
     * A duplicate is a validation failure too, so the pipeline stops and nothing is written.
     */
    public void markDuplicate(String errorMessage) {
        markValidationFailed(errorMessage);
        this.duplicateCommand = true;
    }

    /**
     * Marks the fill as a repeat: an execution with its {@code (orderId, execId)} is stored
     * (SPEC-0135). A validation failure too, so the pipeline stops and nothing is written. Not
     * {@link #markDuplicate}: that is about the commandId. REST answers both with 409 (SPEC-0145).
     */
    public void markAlreadyApplied(String errorMessage) {
        markValidationFailed(errorMessage);
        this.alreadyApplied = true;
    }

    /**
     * Marks the command as reusing an id with other content (SPEC-0205). A validation failure, so the
     * pipeline stops and nothing is written, and no repeat: the command was never applied.
     */
    public void markConflict(RepeatConflict conflict) {
        markValidationFailed(conflict.reason());
        this.conflict = conflict;
    }

    /**
     * Checks if the context is in a valid state for processing.
     *
     * @return true if validation passed and no errors occurred
     */
    public boolean isValid() {
        return validationPassed && errorMessage == null;
    }

    /**
     * Checks if an order is present in the context.
     *
     * @return true if order is not null
     */
    public boolean hasOrder() {
        return order != null;
    }

    /**
     * Checks if an execution is present in the context.
     *
     * @return true if execution is not null
     */
    public boolean hasExecution() {
        return execution != null;
    }

    /**
     * The command type, as {@code oms.command_type}: the {@code commandType} metadata the processor
     * set, else the command's class name. A bounded set, so it is safe as a metric tag (SPEC-0082).
     */
    @Override
    public Map<String, String> lowCardinalityObservationKeys() {
        String commandType = this.<String>getMetadata("commandType")
                .orElse(command != null ? command.getClass().getSimpleName() : null);
        return commandType == null ? Map.of() : Map.of("oms.command_type", commandType);
    }

    /**
     * The order and correlation ids, as {@code oms.order_id} and {@code oms.correlation_id}: span
     * attributes only (SPEC-0082). The order id is the order's, else the one generated in this run,
     * else the execution's.
     */
    @Override
    public Map<String, String> highCardinalityObservationKeys() {
        Map<String, String> keys = new HashMap<>();
        String orderId = order != null && order.getOrderId() != null
                ? order.getOrderId()
                : generatedOrderId != null
                        ? generatedOrderId
                        : execution != null ? execution.getOrderId() : null;
        if (orderId != null) {
            keys.put("oms.order_id", orderId);
        }
        if (command != null && command.getCorrelationId() != null) {
            keys.put("oms.correlation_id", command.getCorrelationId());
        }
        return keys;
    }
}
