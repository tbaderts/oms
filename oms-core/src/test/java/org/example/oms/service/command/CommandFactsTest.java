package org.example.oms.service.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.example.common.model.Execution;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.Side;
import org.example.common.model.State;
import org.example.common.model.cmd.ExecutionBustCmd;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.model.cmd.OrderReplaceCmd;
import org.example.common.model.cmd.OrderReplaceRequestCmd;
import org.example.oms.service.ProcessorResult;
import org.example.oms.service.execution.ExecutionLifecycleAction;
import org.junit.jupiter.api.Test;

/** SPEC-0141: the facts an applied command's log line names. */
class CommandFactsTest {

    /** AC-1. A MARKET order has no price: a null prints as "-". */
    @Test
    void createNamesAccountSymbolSideAndQuantity() {
        Order order = Order.builder().account("ACC-1").symbol("AAPL").side(Side.BUY).orderQty(new BigDecimal("100"))
                .ordType(OrdType.MARKET).state(State.UNACK).build();

        assertThat(CommandFacts.of(new OrderCreateCmd(), result(order)))
                .isEqualTo("account=ACC-1 symbol=AAPL side=BUY orderQty=100 ordType=MARKET price=- state=UNACK");
    }

    /** AC-2. Decimals print plainly, never as 1E+2. */
    @Test
    void fillNamesExecIdQuantitiesAndState() {
        Order order = Order.builder().cumQty(new BigDecimal("1E+2")).leavesQty(new BigDecimal("0.0000")).state(State.FILLED).build();
        Execution execution = Execution.builder().execId("EX-1").lastQty(new BigDecimal("40")).lastPx(new BigDecimal("170.25")).build();

        assertThat(CommandFacts.of(new ExecutionCreateCmd(), ProcessorResult.builder().order(order).execution(execution).build()))
                .isEqualTo("execId=EX-1 lastQty=40 lastPx=170.25 cumQty=100 leavesQty=0.0000 state=FILLED");
    }

    @Test
    void replaceNamesTheValuesAndThePendingOnesWhenSet() {
        Order replaced = Order.builder().state(State.LIVE).orderQty(new BigDecimal("80")).price(new BigDecimal("171")).build();
        Order requested = replaced.toBuilder().pendingOrderQty(new BigDecimal("60")).pendingPrice(new BigDecimal("172")).build();

        assertThat(CommandFacts.of(new OrderReplaceCmd(), result(replaced))).isEqualTo("state=LIVE orderQty=80 price=171");
        assertThat(CommandFacts.of(new OrderReplaceRequestCmd(), result(requested)))
                .isEqualTo("state=LIVE orderQty=80 price=171 pendingOrderQty=60 pendingPrice=172");
    }

    @Test
    void placementNamesTheMarketOrder() {
        Order client = Order.builder().state(State.LIVE).placeQty(new BigDecimal("60")).build();

        assertThat(CommandFacts.of(new OrderPlaceCmd(), ProcessorResult.builder().order(client).resultId("ORD-M").build()))
                .isEqualTo("state=LIVE placeQty=60 marketOrderId=ORD-M");
    }

    @Test
    void bustNamesTheExecutionAndTheRecomputedQuantities() {
        Order order = Order.builder().cumQty(BigDecimal.ZERO).leavesQty(BigDecimal.TEN).state(State.LIVE).build();

        assertThat(CommandFacts.of(new ExecutionBustCmd(), ProcessorResult.builder()
                        .order(order).resultId("EX-1").action(ExecutionLifecycleAction.BUST).build()))
                .isEqualTo("execId=EX-1 action=BUST cumQty=0 leavesQty=10 state=LIVE");
    }

    @Test
    void everyOtherCommandNamesTheState() {
        assertThat(CommandFacts.of(new OrderAcceptCmd(), result(Order.builder().state(State.LIVE).build()))).isEqualTo("state=LIVE");
        assertThat(CommandFacts.of(new OrderAcceptCmd(), result(null))).as("no order in the result").isEqualTo("state=-");
    }

    private static ProcessorResult result(Order order) {
        return ProcessorResult.builder().order(order).build();
    }
}
