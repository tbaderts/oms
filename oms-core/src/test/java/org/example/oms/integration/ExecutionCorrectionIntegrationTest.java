package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.example.common.model.Execution;
import org.example.common.model.ExecutionStatus;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.model.msg.OrderExecution;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

/** SPEC-0030 AC-5 and AC-6: a correcting execution replaces the one it names. */
class ExecutionCorrectionIntegrationTest extends AbstractOrderTreeIntegrationTest {

    Execution execution(String orderId, String execId) {
        return executionRepository.findByOrderIdAndExecId(orderId, execId).orElseThrow();
    }

    /** AC-5: S (1000; E1 300 at 170, E2 200 at 172), E1 corrected to 250 at 171. */
    @Test
    void correctionReplacesTheExecution() throws Exception {
        String s = ack(createDefaultOrder("1000"));
        fillMarket(s + "-E1", s, "300", "170");
        fillMarket(s + "-E2", s, "200", "172");

        MockHttpServletResponse response = postCommand(correctJson(s, s + "-E1", s + "-E1-C", "250", "171"));

        assertEquals(200, response.getStatus(), response.getContentAsString());
        // The API reports the correcting execution (ProcessorResult#resultId, SPEC-0108).
        assertTrue(response.getContentAsString().contains("\"id\":\"" + s + "-E1-C\""), response.getContentAsString());
        assertEquals(ExecutionStatus.CORRECTED, execution(s, s + "-E1").getStatus());
        Execution c = execution(s, s + "-E1-C");
        assertEquals(ExecutionStatus.APPLIED, c.getStatus());
        assertEquals(s + "-E1", c.getExecRefId());
        assertEquals("G", c.getExecType());
        assertEquals(0, new BigDecimal("250").compareTo(c.getLastQty()));
        assertEquals(0, new BigDecimal("171").compareTo(c.getLastPx()));
        Order o = order(s);
        assertEquals(State.LIVE, o.getState());
        assertEquals(0, new BigDecimal("450").compareTo(o.getCumQty()));
        assertEquals(0, new BigDecimal("550").compareTo(o.getLeavesQty()));
        BigDecimal avgPx = new BigDecimal("77150").divide(new BigDecimal("450"), 8, RoundingMode.HALF_EVEN); // 250×171 + 200×172
        assertEquals(0, avgPx.compareTo(o.getAvgPx()), o.getAvgPx().toString());
        OrderEvent event = lastEvent(s);
        assertEquals(Event.EXEC_CORRECT, event.getEvent());
        assertEquals(s + "-E1", event.getExecId());
        assertEquals(event.getVersion(), c.getOrderVersion());

        org.example.common.model.msg.Execution corrected = awaitRecord("oms_executions",
                org.example.common.model.msg.Execution.class,
                r -> (s + "-E1").equals(r.getExecId()) && "G".equals(r.getExecType()));
        assertEquals(s + "-E1", corrected.getExecRefId(), "the corrected execution names itself (D10)");
        assertEquals(0, new BigDecimal("300").compareTo(corrected.getLastQty()));
        org.example.common.model.msg.Execution onExecutions = awaitRecord("oms_executions",
                org.example.common.model.msg.Execution.class, r -> (s + "-E1-C").equals(r.getExecId()));
        assertEquals("G", onExecutions.getExecType());
        assertEquals(s + "-E1", onExecutions.getExecRefId());
        OrderExecution onOrderExecutions = awaitRecord("oms_order_executions", OrderExecution.class,
                r -> (s + "-E1-C").equals(r.getExecId()));
        assertEquals("G", onOrderExecutions.getExecType());
        assertEquals(s + "-E1", onOrderExecutions.getExecRefId());
        assertEquals(0, new BigDecimal("450").compareTo(onOrderExecutions.getCumQty()));
    }

    /** SPEC-0170 AC-6: the correcting execution's record equals its stored row, the corrected one's does not. */
    @Test
    void onlyTheCorrectedFillNamesStoredValues() throws Exception {
        String s = ack(createDefaultOrder("1000"));
        fillMarket(s + "-E1", s, "300", "170");

        assertEquals(200, postCommand(correctJson(s, s + "-E1", s + "-E1-C", "250", "171")).getStatus());

        assertStoredValues(execution(s, s + "-E1"), awaitRecord("oms_executions",
                org.example.common.model.msg.Execution.class,
                r -> (s + "-E1").equals(r.getExecId()) && "G".equals(r.getExecType())));
        assertNull(awaitRecord("oms_executions", org.example.common.model.msg.Execution.class,
                r -> (s + "-E1-C").equals(r.getExecId())).getStored());
    }

    /** SPEC-0143 AC-4. */
    @Test
    void correctionMovesTheNotional() throws Exception {
        String o = ack(createDefaultOrder("500"));
        fillMarket(o + "-F1", o, "100", "10.00");
        assertEquals(0, new BigDecimal("1000").compareTo(order(o).getNotional()));

        assertEquals(200, postCommand(correctJson(o, o + "-F1", o + "-F1-C", "80", "10.05")).getStatus());

        assertEquals(0, new BigDecimal("804").compareTo(order(o).getNotional()));
        assertEquals(0, new BigDecimal("10.05").compareTo(order(o).getAvgPx()));
    }

    /** AC-5: a correction that leaves nothing open makes a LIVE order FILLED. */
    @Test
    void correctionToFullFillsTheOrder() throws Exception {
        String o = ack(createDefaultOrder("500"));
        fillMarket(o + "-F1", o, "400", "170");

        assertEquals(200, postCommand(correctJson(o, o + "-F1", o + "-F1-C", "500", "170")).getStatus());

        assertEquals(State.FILLED, order(o).getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(order(o).getLeavesQty()));
    }

    /** AC-5: a correction down on a FILLED order reopens it. */
    @Test
    void correctionDownReopensAFilledOrder() throws Exception {
        String o = ack(createDefaultOrder("500"));
        fillMarket(o + "-F1", o, "500", "170");
        assertEquals(State.FILLED, order(o).getState());

        assertEquals(200, postCommand(correctJson(o, o + "-F1", o + "-F1-C", "450", "170")).getStatus());

        assertEquals(State.LIVE, order(o).getState());
        assertEquals(0, new BigDecimal("50").compareTo(order(o).getLeavesQty()));
    }

    /** AC-6: unsound corrections change nothing. */
    @Test
    void unsoundCorrectionsAreRefused() throws Exception {
        String o = ack(createDefaultOrder("500"));
        fillMarket(o + "-F1", o, "300", "170");
        fillMarket(o + "-F2", o, "100", "170");
        long version = order(o).getTxNr();

        for (String json : new String[] {
                correctJson(o, o + "-F1", o + "-F1-C", "0", "170"),
                correctJson(o, o + "-F1", o + "-F1-C", "300", "0"),
                correctJson(o, o + "-F1", o + "-F2", "300", "170"),
                correctJson(o, o + "-F1", o + "-F1-C", "401", "170"),
                correctJson(o, "NO-SUCH", o + "-X-C", "300", "170")}) {
            MockHttpServletResponse response = postCommand(json);
            assertEquals(400, response.getStatus(), json + " -> " + response.getContentAsString());
            assertTrue(response.getContentAsString().contains("urn:oms:error:execution-refused"), response.getContentAsString());
        }

        assertEquals(version, order(o).getTxNr());
        assertEquals(ExecutionStatus.APPLIED, execution(o, o + "-F1").getStatus());
        assertTrue(executionRepository.findByOrderIdAndExecId(o, o + "-F1-C").isEmpty());

        // A corrected execution cannot be corrected or busted again (D7).
        assertEquals(200, postCommand(correctJson(o, o + "-F1", o + "-F1-C", "250", "170")).getStatus());
        assertEquals(400, postCommand(correctJson(o, o + "-F1", o + "-F1-D", "200", "170")).getStatus());
        assertEquals(400, postCommand(bustJson("ExecutionBustCmd", o, o + "-F1", null)).getStatus());
        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", o, o + "-F1-C", null)).getStatus(),
                "the correcting execution is the one to bust");
        assertEquals(0, new BigDecimal("100").compareTo(order(o).getCumQty()));
    }
}
