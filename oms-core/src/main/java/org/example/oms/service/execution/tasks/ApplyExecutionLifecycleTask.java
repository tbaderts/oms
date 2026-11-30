package org.example.oms.service.execution.tasks;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskExecutionException;
import org.example.common.orchestration.TaskResult;
import org.example.common.state.OrderStateMachines;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.execution.ExecutionCorrection;
import org.example.oms.service.execution.ExecutionLifecycleAction;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Recomputes the order without the execution taken off, plus the correcting one for a correction
 * (SPEC-0030), and saves it:
 *
 * <ul>
 *   <li>{@code cumQty} less the execution's {@code lastQty} (plus the correcting {@code lastQty});
 *   <li>{@code leavesQty} = {@code orderQty} − {@code cumQty} while the order is LIVE or FILLED; a
 *       finished order keeps nothing open (SPEC-0022 D13);
 *   <li>{@code avgPx} from the stored notional of the executions still applied, null at no quantity;
 *   <li>FILLED with quantity reopened becomes LIVE, LIVE with nothing open becomes FILLED, through the
 *       order's state machine; every other state stays.
 * </ul>
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class ApplyExecutionLifecycleTask implements Task<OrderTaskContext> {

    private static final int SCALE = 8;

    private final ExecutionRepository executionRepository;
    private final OrderRepository orderRepository;
    private final OrderStateMachines stateMachines;

    @Override
    public TaskResult execute(OrderTaskContext context) throws TaskExecutionException {
        Order order = context.getOrder();
        Execution target = context.<Execution>get(ExecutionLifecycleAction.TARGET).orElseThrow(
                () -> new TaskExecutionException(getName(), "The execution to take off is not in the context"));
        ExecutionCorrection correction = context.<ExecutionCorrection>get(ExecutionCorrection.KEY).orElse(null);

        BigDecimal addedQty = correction != null ? correction.lastQty() : BigDecimal.ZERO;
        BigDecimal addedNotional = correction != null ? correction.lastQty().multiply(correction.lastPx()) : BigDecimal.ZERO;
        BigDecimal cumQty = orZero(order.getCumQty()).subtract(target.getLastQty()).add(addedQty)
                .setScale(SCALE, RoundingMode.UNNECESSARY);
        // The target still counts in the stored sum: its status changes when the event is recorded.
        BigDecimal notional = executionRepository.sumNotionalByOrderId(order.getOrderId())
                .subtract(target.getLastQty().multiply(target.getLastPx()))
                .add(addedNotional);
        BigDecimal avgPx = cumQty.signum() == 0 ? null : notional.divide(cumQty, SCALE, RoundingMode.HALF_EVEN);

        State state = order.getState();
        boolean open = state == State.LIVE || state == State.FILLED;
        BigDecimal leavesQty = open
                ? order.getOrderQty().subtract(cumQty).setScale(SCALE, RoundingMode.UNNECESSARY)
                : BigDecimal.ZERO.setScale(SCALE);
        State newState = state;
        if (state == State.FILLED && leavesQty.signum() > 0) {
            newState = State.LIVE;
        } else if (state == State.LIVE && leavesQty.signum() == 0) {
            newState = State.FILLED;
        }
        if (newState != state && !stateMachines.forOrder(order).isValidTransition(state, newState)) {
            throw new TaskExecutionException(getName(), String.format(
                    "Invalid state transition from %s to %s for order %s", state, newState, order.getOrderId()));
        }

        Order saved = orderRepository.save(order.toBuilder()
                .cumQty(cumQty)
                .leavesQty(leavesQty)
                .avgPx(avgPx)
                .state(newState)
                .transactTime(Instant.now())
                .build());
        context.setOrder(saved);

        log.info("Took execution {} off order {}{}: cumQty {} -> {}, leavesQty {}, avgPx {}, state {} -> {}",
                target.getExecId(), order.getOrderId(),
                correction != null ? " for " + correction.execId() : "",
                order.getCumQty(), cumQty, leavesQty, avgPx, state, newState);
        return TaskResult.success(getName(), "Order " + order.getOrderId() + " recomputed: cumQty " + cumQty + ", state " + newState);
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    @Override
    public int getOrder() {
        return 200;
    }
}
