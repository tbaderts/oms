package org.omslab.core.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.Instant;

import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.model.msg.OrderExecution;
import org.omslab.core.service.AppendedEvent;
import org.junit.jupiter.api.Test;

/** SPEC-0030: a bust or correction record names the execution it refers to (FIX ExecRefID). */
class ExecutionMessageMapperTest {

    private final ExecutionMessageMapper executionMapper = new ExecutionMessageMapper();
    private final OrderExecutionMessageMapper orderExecutionMapper = new OrderExecutionMessageMapper();

    private static Execution execution(String execRefId) {
        return Execution.builder()
                .orderId("ORD-1")
                .execId("EX-1-C")
                .execRefId(execRefId)
                .execType("G")
                .lastQty(new BigDecimal("250"))
                .lastPx(new BigDecimal("171"))
                .cumQty(new BigDecimal("450"))
                .leavesQty(new BigDecimal("550"))
                .transactTime(Instant.parse("2026-11-30T10:00:00Z"))
                .build();
    }

    @Test
    void executionRecordCarriesExecRefId() {
        org.omslab.common.model.msg.Execution record = executionMapper.toExecutionMessageUnderRoot(execution("EX-1"), "ORD-1", "A1", new AppendedEvent(904L, 4L));

        assertEquals("EX-1", record.getExecRefId());
        assertEquals("G", record.getExecType());
    }

    @Test
    void orderExecutionRecordCarriesExecRefId() {
        Order order = Order.builder().orderId("ORD-1").orderQty(new BigDecimal("1000")).build();

        OrderExecution record = orderExecutionMapper.toOrderExecutionMessage(
                execution("EX-1"), order, new AppendedEvent(904L, 4L), Instant.parse("2026-11-30T10:00:01Z"));

        assertEquals("EX-1", record.getExecRefId());
    }

    /** SPEC-0105 AC-9: the execution record carries its order's account, for filtering by entitlement. */
    @Test
    void accountComesFromTheOrder() {
        Order order = Order.builder().orderId("ORD-1").account("A1").orderQty(new BigDecimal("1000")).build();

        assertEquals("A1", executionMapper.toExecutionMessage(execution(null), order, new AppendedEvent(904L, 4L)).getAccount());
        assertEquals("A1", executionMapper.toExecutionMessageUnderRoot(execution(null), "ORD-1", "A1", new AppendedEvent(904L, 4L)).getAccount());
        assertNull(executionMapper.toExecutionMessage(execution(null), null, new AppendedEvent(904L, 4L)).getAccount(),
                "a legacy row without its order publishes no account");
    }

    @Test
    void aFillHasNoExecRefId() {
        assertNull(executionMapper.toExecutionMessageUnderRoot(execution(null), "ORD-1", null, new AppendedEvent(901L, 1L)).getExecRefId());
    }
}
