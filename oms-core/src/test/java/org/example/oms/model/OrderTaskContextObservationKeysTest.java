package org.example.oms.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.junit.jupiter.api.Test;

/** The pipeline observation keys an order context supplies (SPEC-0082). */
class OrderTaskContextObservationKeysTest {

    @Test
    void createCommandSuppliesTypeOrderIdAndCorrelationId() {
        OrderTaskContext context = new OrderTaskContext(Order.builder().orderId("ORD-1").build());
        OrderCreateCmd command = new OrderCreateCmd();
        command.setCorrelationId("CORR-1");
        context.setCommand(command);
        context.putMetadata("commandType", "OrderCreateCmd");

        assertEquals(Map.of("oms.command_type", "OrderCreateCmd"), context.lowCardinalityObservationKeys());
        assertEquals(
                Map.of("oms.order_id", "ORD-1", "oms.correlation_id", "CORR-1"),
                context.highCardinalityObservationKeys());
    }

    @Test
    void commandTypeFallsBackToTheCommandClass() {
        OrderTaskContext context = new OrderTaskContext(Order.builder().orderId("ORD-2").build());
        context.setCommand(new OrderAcceptCmd());

        assertEquals(Map.of("oms.command_type", "OrderAcceptCmd"), context.lowCardinalityObservationKeys());
    }

    @Test
    void orderIdFallsBackToGeneratedIdThenExecution() {
        OrderTaskContext generated = new OrderTaskContext(Order.builder().build());
        generated.setGeneratedOrderId("ORD-GEN");
        assertEquals("ORD-GEN", generated.highCardinalityObservationKeys().get("oms.order_id"));

        OrderTaskContext execution = new OrderTaskContext((Order) null);
        execution.setCommand(new ExecutionCreateCmd());
        execution.setExecution(Execution.builder().orderId("ORD-EXE").build());
        assertEquals("ORD-EXE", execution.highCardinalityObservationKeys().get("oms.order_id"));
    }

    @Test
    void absentValuesAreLeftOut() {
        OrderTaskContext context = new OrderTaskContext((Order) null);

        assertTrue(context.lowCardinalityObservationKeys().isEmpty());
        assertTrue(context.highCardinalityObservationKeys().isEmpty());
    }
}
