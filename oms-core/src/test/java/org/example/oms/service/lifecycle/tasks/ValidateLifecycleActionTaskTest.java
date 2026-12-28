package org.example.oms.service.lifecycle.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.example.common.model.CancelState;
import org.example.common.model.Leg;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.Side;
import org.example.common.model.State;
import org.example.common.state.OrderStateMachines;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.lifecycle.LifecycleAction;
import org.example.oms.service.lifecycle.ReplaceValues;
import org.example.oms.service.tree.TreeLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * SPEC-0044 AC-11: moving the cancel-state rules into a state machine configuration changes no
 * decision. Every combination of order state, cancel state and open quantity is checked against the
 * preconditions as they were hand-coded before.
 */
class ValidateLifecycleActionTaskTest {

    private final ValidateLifecycleActionTask task = new ValidateLifecycleActionTask(new OrderStateMachines(), org.mockito.Mockito.mock(org.example.oms.repository.OrderRepository.class));

    static Stream<Arguments> combinations() {
        List<Arguments> all = new ArrayList<>();
        List<CancelState> cancelStates = new ArrayList<>();
        cancelStates.add(null);
        cancelStates.addAll(List.of(CancelState.values()));
        for (LifecycleAction action : List.of(LifecycleAction.CANCEL_REQUEST, LifecycleAction.CANCEL_REJECT)) {
            for (State state : State.values()) {
                for (CancelState cancelState : cancelStates) {
                    for (BigDecimal leaves : List.of(BigDecimal.ZERO, new BigDecimal("40"))) {
                        all.add(Arguments.of(action, state, cancelState, leaves));
                    }
                }
            }
        }
        return all.stream();
    }

    @ParameterizedTest(name = "{0} on {1}/{2} leaves {3}")
    @MethodSource("combinations")
    void cancelRulesMatchThePreviousPreconditions(
            LifecycleAction action, State state, CancelState cancelState, BigDecimal leaves) {
        Order order = Order.builder()
                .orderId("ORD-1")
                .state(state)
                .cancelState(cancelState)
                .leavesQty(leaves)
                .build();
        OrderTaskContext context = new OrderTaskContext(order);
        context.setLifecycleAction(action);

        boolean allowed = task.execute(context).isSuccess();

        assertEquals(previousRule(action, state, cancelState, leaves), allowed);
    }

    /**
     * SPEC-0178 D3: a market order that is already beyond its client's limit can be made smaller at the price it has;
     * moving its price is checked, also when the new one is less far beyond.
     */
    @Test
    void aReplaceThatKeepsThePriceIsNotCheckedAgainstTheLimit() {
        assertEquals(null, replaceOfAnOrderAt175(null));
        assertEquals(null, replaceOfAnOrderAt175("175.00"));
        assertEquals("price 172 is beyond the limit 170 of client order C-1 (BUY: at most 170)", replaceOfAnOrderAt175("172"));
        assertEquals(null, replaceOfAnOrderAt175("170"));
    }

    /** Asks for 50 instead of 100 on a market order at 175 under a client BUY at 170; returns why it was refused, or null. */
    private String replaceOfAnOrderAt175(String price) {
        Order client = Order.builder().orderId("C-1").leg(Leg.CLI).state(State.LIVE).side(Side.BUY).ordType(OrdType.LIMIT)
                .price(new BigDecimal("170")).orderQty(new BigDecimal("1000")).placeQty(new BigDecimal("100")).build();
        Order market = Order.builder().orderId("M-1").parentOrderId("C-1").leg(Leg.MKT).state(State.LIVE).side(Side.BUY)
                .ordType(OrdType.LIMIT).price(new BigDecimal("175")).orderQty(new BigDecimal("100"))
                .cumQty(BigDecimal.ZERO).leavesQty(new BigDecimal("100")).build();
        OrderTaskContext context = new OrderTaskContext(market);
        context.setLifecycleAction(LifecycleAction.REPLACE_REQUEST);
        context.put(TreeLock.ROOT, client);
        context.put(ReplaceValues.KEY, new ReplaceValues(new BigDecimal("50"), price != null ? new BigDecimal(price) : null));

        return task.execute(context).isSuccess() ? null : context.getErrorMessage();
    }

    /**
     * The preconditions as ValidateLifecycleActionTask hand-coded them before SPEC-0044, with one
     * deliberate change in SPEC-0023: a cancel reject on an order in PMOD is the venue refusing its
     * replace (FIX CxlRejResponseTo 2), allowed like the refusal of a pending cancel.
     */
    private static boolean previousRule(LifecycleAction action, State state, CancelState cancelState, BigDecimal leaves) {
        return switch (action) {
            case CANCEL_REQUEST -> state == State.LIVE && leaves.signum() > 0 && cancelState != CancelState.PCXL;
            case CANCEL_REJECT -> (cancelState == CancelState.PCXL || cancelState == CancelState.PMOD) && state != State.CLOSED;
            default -> throw new IllegalArgumentException(action.name());
        };
    }
}
