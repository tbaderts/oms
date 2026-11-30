package org.example.oms.service.execution.tasks;

import java.math.BigDecimal;

import org.example.common.model.Execution;
import org.example.common.model.ExecutionStatus;
import org.example.common.model.Leg;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.service.execution.ExecutionCorrection;
import org.example.oms.service.execution.ExecutionLifecycleAction;
import org.example.oms.service.tree.TreeLock;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Checks a bust, whack or correction against the order it addresses (SPEC-0030), before anything is
 * written: the execution exists and is APPLIED, and a correction's values are sound and do not
 * overfill the order. A refusal is a result with its reason.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class ValidateExecutionLifecycleTask implements Task<OrderTaskContext> {

    private final ExecutionRepository executionRepository;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Order order = context.getOrder();
        ExecutionLifecycleAction action = context.<ExecutionLifecycleAction>get(ExecutionLifecycleAction.KEY).orElseThrow();
        String execId = context.<String>get(ExecutionLifecycleAction.EXEC_ID).orElse(null);

        Execution target = execId == null ? null
                : executionRepository.findByOrderIdAndExecId(order.getOrderId(), execId).orElse(null);
        if (target == null) {
            return refuse(context, "No execution " + execId + " on order " + order.getOrderId());
        }
        // CORRECTED -> BUSTED is in the status machine, but the venue busts the correcting execution, which
        // is APPLIED (SPEC-0030 D7): every action needs an APPLIED execution.
        if (target.getStatus() != ExecutionStatus.APPLIED) {
            return refuse(context, action.getEvent() + " not allowed for execution " + execId + " of order "
                    + order.getOrderId() + " in status " + target.getStatus());
        }
        context.put(ExecutionLifecycleAction.TARGET, target);

        if (action == ExecutionLifecycleAction.CORRECT) {
            ExecutionCorrection correction = context.<ExecutionCorrection>get(ExecutionCorrection.KEY).orElse(null);
            String problem = correctionProblem(order, target, correction);
            if (problem == null) {
                problem = clientProblem(order, target, correction, context.<Order>get(TreeLock.ROOT).orElse(null));
            }
            if (problem != null) {
                return refuse(context, problem);
            }
        }
        return TaskResult.success(getName(), action + " of " + execId + " on order " + order.getOrderId() + " is valid");
    }

    private String correctionProblem(Order order, Execution target, ExecutionCorrection correction) {
        if (correction == null) {
            return "A correction needs the correcting execution";
        }
        if (correction.execId() == null || correction.execId().isBlank()) {
            return "execId of the correcting execution is required";
        }
        if (!isPositive(correction.lastQty())) {
            return "lastQty must be positive";
        }
        if (!isPositive(correction.lastPx())) {
            return "lastPx must be positive";
        }
        if (executionRepository.existsByOrderIdAndExecId(order.getOrderId(), correction.execId())) {
            return "Execution " + correction.execId() + " already exists on order " + order.getOrderId();
        }
        BigDecimal cumQty = orZero(order.getCumQty()).subtract(target.getLastQty()).add(correction.lastQty());
        if (cumQty.compareTo(order.getOrderQty()) > 0) {
            return String.format("Correction would cause cumQty (%s) to exceed orderQty (%s)",
                    cumQty.stripTrailingZeros().toPlainString(), order.getOrderQty().stripTrailingZeros().toPlainString());
        }
        return null;
    }

    /**
     * A correction up on a market order must fit its client order (SPEC-0030): its executed quantity, and
     * its placed quantity when the market order is finished and so does not give the change back from
     * its open quantity. A bust only ever lowers both.
     */
    private static String clientProblem(Order child, Execution target, ExecutionCorrection correction, Order client) {
        if (client == null || client.getLeg() != Leg.CLI || !client.getOrderId().equals(child.getParentOrderId())) {
            return null;
        }
        BigDecimal cumDelta = correction.lastQty().subtract(target.getLastQty());
        boolean open = child.getState() == State.LIVE || child.getState() == State.FILLED;
        BigDecimal placeDelta = open ? BigDecimal.ZERO : cumDelta;
        BigDecimal clientCum = orZero(client.getCumQty()).add(cumDelta);
        BigDecimal clientPlaced = orZero(client.getPlaceQty()).add(placeDelta);
        if (clientCum.compareTo(client.getOrderQty()) > 0 || clientPlaced.compareTo(client.getOrderQty()) > 0) {
            return "Correction would overfill client order " + client.getOrderId() + ": executed "
                    + clientCum.stripTrailingZeros().toPlainString() + ", placed " + clientPlaced.stripTrailingZeros().toPlainString()
                    + " of " + client.getOrderQty().stripTrailingZeros().toPlainString();
        }
        return null;
    }

    private TaskResult refuse(OrderTaskContext context, String reason) {
        context.markValidationFailed(reason);
        log.warn("Execution lifecycle command refused: {}", reason);
        return TaskResult.failed(getName(), reason);
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    @Override
    public int getOrder() {
        return 100;
    }
}
