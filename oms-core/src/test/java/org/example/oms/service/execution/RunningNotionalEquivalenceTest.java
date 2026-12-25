package org.example.oms.service.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.state.OrderStateMachines;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.execution.tasks.ApplyExecutionLifecycleTask;
import org.example.oms.service.execution.tasks.CalculateOrderQuantitiesTask;
import org.example.oms.service.execution.tasks.UpdateOrderTask;
import org.junit.jupiter.api.Test;

/**
 * SPEC-0143 AC-10: the tasks give the average price that summing the fills in force gives, after every
 * step of any sequence of fills, busts and corrections. The sum below is the calculation the tasks
 * made before this ticket, written out here so that it does not depend on {@link Notional}.
 */
class RunningNotionalEquivalenceTest {

    private final OrderRepository orders = mock(OrderRepository.class, withSettings().stubOnly());
    private final CalculateOrderQuantitiesTask calculate = new CalculateOrderQuantitiesTask();
    private final UpdateOrderTask update = new UpdateOrderTask(orders);
    private final ApplyExecutionLifecycleTask takeOff = new ApplyExecutionLifecycleTask(orders, new OrderStateMachines());

    @Test
    void everySequenceGivesTheSummedAvgPx() throws Exception {
        when(orders.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
        Random random = new Random(143);
        for (int sequence = 0; sequence < 1_000; sequence++) {
            List<Execution> inForce = new ArrayList<>();
            Order order = Order.builder().orderId("ORD-1").orderQty(new BigDecimal("1000000000")).state(State.LIVE).build();
            for (int step = 0; step < 30; step++) {
                int kind = inForce.isEmpty() ? 0 : random.nextInt(4); // two fills to one bust and one correction
                order = switch (kind) {
                    case 2 -> takenOff(order, inForce.remove(random.nextInt(inForce.size())), null);
                    case 3 -> {
                        Execution target = inForce.remove(random.nextInt(inForce.size()));
                        Execution correcting = execution(random);
                        inForce.add(correcting);
                        yield takenOff(order, target, correcting);
                    }
                    default -> {
                        Execution fill = execution(random);
                        inForce.add(fill);
                        yield filled(order, fill);
                    }
                };

                assertEquals(summedAvgPx(inForce), order.getAvgPx(), "sequence " + sequence + " step " + step);
                if (inForce.isEmpty()) {
                    assertEquals(0, order.getNotional().signum(), "nothing left, exactly");
                }
            }
        }
    }

    private Order filled(Order order, Execution fill) throws Exception {
        OrderTaskContext context = new OrderTaskContext(order);
        context.setExecution(fill);
        assertTrue(calculate.execute(context).isSuccess());
        context.setNewOrderState(State.LIVE);
        assertTrue(update.execute(context).isSuccess());
        return context.getOrder();
    }

    private Order takenOff(Order order, Execution target, Execution correcting) throws Exception {
        OrderTaskContext context = new OrderTaskContext(order);
        context.put(ExecutionLifecycleAction.TARGET, target);
        if (correcting != null) {
            context.put(ExecutionCorrection.KEY,
                    new ExecutionCorrection("C", correcting.getLastQty(), correcting.getLastPx(), null));
        }
        assertTrue(takeOff.execute(context).isSuccess());
        return context.getOrder();
    }

    private static BigDecimal summedAvgPx(List<Execution> fills) {
        BigDecimal qty = fills.stream().map(Execution::getLastQty).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal notional = fills.stream().map(f -> f.getLastQty().multiply(f.getLastPx())).reduce(BigDecimal.ZERO, BigDecimal::add);
        return qty.signum() == 0 ? null : notional.divide(qty, 8, RoundingMode.HALF_EVEN);
    }

    private static Execution execution(Random random) {
        return Execution.builder().orderId("ORD-1").execId("E").lastQty(decimal(random, 1_000_000)).lastPx(decimal(random, 5_000)).build();
    }

    /** A value of up to eight decimals, above zero. */
    private static BigDecimal decimal(Random random, int bound) {
        int scale = random.nextInt(9);
        return BigDecimal.valueOf(random.nextLong(1, (long) bound * (long) Math.pow(10, scale)), scale);
    }
}
