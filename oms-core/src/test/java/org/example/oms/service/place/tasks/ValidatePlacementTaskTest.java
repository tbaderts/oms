package org.example.oms.service.place.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import java.math.BigDecimal;

import org.example.common.model.Leg;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.Side;
import org.example.common.model.State;
import org.example.common.model.TimeInForce;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.OrderRepository;
import org.junit.jupiter.api.Test;

/** SPEC-0102 AC-6: a placement that carries its own price must have it positive. SPEC-0178: and within the client's limit. */
class ValidatePlacementTaskTest {

    private final ValidatePlacementTask task = new ValidatePlacementTask(mock(OrderRepository.class));

    private static Order client() {
        return Order.builder().orderId("CLI-1").leg(Leg.CLI).state(State.LIVE).side(Side.BUY)
                .ordType(OrdType.LIMIT).price(new BigDecimal("170")).timeInForce(TimeInForce.DAY)
                .orderQty(new BigDecimal("100")).placeQty(BigDecimal.ZERO).build();
    }

    private static OrderTaskContext context(BigDecimal price) {
        OrderTaskContext context = new OrderTaskContext();
        context.setCommand(new OrderPlaceCmd().type("OrderPlaceCmd").orderId("CLI-1")
                .orderQty(new BigDecimal("10")).price(price));
        context.put(PlaceOrderTask.CLIENT, client());
        return context;
    }

    @Test
    void refusesNonPositivePrice() {
        for (String price : new String[] {"0", "-1"}) {
            OrderTaskContext context = context(new BigDecimal(price));

            TaskResult result = task.execute(context);

            assertEquals(TaskResult.Status.FAILED, result.getStatus(), price);
            assertEquals("price must be positive", context.getErrorMessage());
        }
    }

    /** SPEC-0178 AC-1, AC-5: by price, and by type before the price. */
    @Test
    void refusesWhatTheClientsLimitDoesNotAllow() {
        OrderTaskContext beyond = context(new BigDecimal("170.01"));
        assertEquals(TaskResult.Status.FAILED, task.execute(beyond).getStatus());
        assertEquals("price 170.01 is beyond the limit 170 of client order CLI-1 (BUY: at most 170)", beyond.getErrorMessage());

        OrderTaskContext market = context(new BigDecimal("170.01"));
        ((OrderPlaceCmd) market.getCommand()).ordType(org.example.common.model.cmd.OrdType.MARKET);
        assertEquals(TaskResult.Status.FAILED, task.execute(market).getStatus());
        assertEquals("a MARKET order has no limit, and client order CLI-1 has a limit of 170", market.getErrorMessage());
    }

    @Test
    void absentOrPositivePricePasses() {
        assertEquals(TaskResult.Status.SUCCESS, task.execute(context(null)).getStatus());
        assertEquals(TaskResult.Status.SUCCESS, task.execute(context(new BigDecimal("169.5"))).getStatus());
    }
}
