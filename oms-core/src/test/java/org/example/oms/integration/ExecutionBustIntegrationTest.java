package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;

import org.example.common.model.Execution;
import org.example.common.model.ExecutionStatus;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.model.msg.OrderExecution;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.service.OrderReplayService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * SPEC-0030 AC-1 to AC-4, AC-6, AC-7 and AC-10: a bust or whack takes one execution off its order, and
 * the order, the event log and both execution topics show it.
 */
class ExecutionBustIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired OrderReplayService replay;

    /** S: 1000 LIVE, E1 300 at 170, E2 200 at 172: cumQty 500, avgPx 170.8. */
    record S(String id, String e1, String e2) {}

    S standalone() throws Exception {
        String s = ack(createDefaultOrder("1000"));
        fillMarket(s + "-E1", s, "300", "170");
        fillMarket(s + "-E2", s, "200", "172");
        assertEquals(0, new BigDecimal("170.8").compareTo(order(s).getAvgPx()));
        return new S(s, s + "-E1", s + "-E2");
    }

    Execution execution(String orderId, String execId) {
        return executionRepository.findByOrderIdAndExecId(orderId, execId).orElseThrow();
    }

    /** AC-1. */
    @Test
    void bustOfPartialFillRecomputesTheOrder() throws Exception {
        S s = standalone();

        MockHttpServletResponse response = postCommand(bustJson("ExecutionBustCmd", s.id(), s.e1(), null));

        assertEquals(200, response.getStatus(), response.getContentAsString());
        Order o = order(s.id());
        assertEquals(State.LIVE, o.getState());
        assertEquals(0, new BigDecimal("200").compareTo(o.getCumQty()));
        assertEquals(0, new BigDecimal("800").compareTo(o.getLeavesQty()));
        assertEquals(0, new BigDecimal("172").compareTo(o.getAvgPx()));
        OrderEvent bust = lastEvent(s.id());
        assertEquals(Event.EXEC_BUST, bust.getEvent());
        assertEquals(s.e1(), bust.getExecId());
        Execution e1 = execution(s.id(), s.e1());
        assertEquals(ExecutionStatus.BUSTED, e1.getStatus());
        assertEquals(bust.getVersion(), e1.getBustedAtVersion());
        assertEquals(ExecutionStatus.APPLIED, execution(s.id(), s.e2()).getStatus());

        org.example.common.model.msg.Execution onExecutions = awaitRecord("oms_executions",
                org.example.common.model.msg.Execution.class,
                r -> s.id().equals(r.getOrderId()) && "H".equals(r.getExecType()));
        assertEquals(s.e1(), onExecutions.getExecId());
        assertEquals(s.e1(), onExecutions.getExecRefId());
        assertEquals(0, new BigDecimal("300").compareTo(onExecutions.getLastQty()));
        assertEquals(0, new BigDecimal("200").compareTo(onExecutions.getCumQty()));
        assertEquals(bust.getVersion(), onExecutions.getOrderVersion());
        OrderExecution onOrderExecutions = awaitRecord("oms_order_executions", OrderExecution.class,
                r -> s.id().equals(r.getOrderId()) && "H".equals(r.getExecType()));
        assertEquals(s.e1(), onOrderExecutions.getExecRefId());
        assertEquals(0, new BigDecimal("200").compareTo(onOrderExecutions.getCumQty()));
        awaitOrderRecord(s.id(), m -> m.getCumQty() != null && m.getCumQty().compareTo(new BigDecimal("200")) == 0);
    }

    /** SPEC-0170 AC-6: a filter of a live stream can judge the fill as the execution search does. */
    @Test
    void theBustRecordNamesTheStoredValues() throws Exception {
        S s = standalone();
        Execution before = execution(s.id(), s.e1());

        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", s.id(), s.e1(), null)).getStatus());

        org.example.common.model.msg.Execution bust = awaitRecord("oms_executions",
                org.example.common.model.msg.Execution.class,
                r -> s.id().equals(r.getOrderId()) && "H".equals(r.getExecType()));
        assertStoredValues(before, bust);
        assertStoredValues(execution(s.id(), s.e1()), bust);
        org.example.common.model.msg.Execution fill = awaitRecord("oms_executions",
                org.example.common.model.msg.Execution.class,
                r -> s.e1().equals(r.getExecId()) && !"H".equals(r.getExecType()));
        assertNull(fill.getStored(), "a fill's record equals its stored row");
    }

    /** SPEC-0143 AC-3. */
    @Test
    void bustTakesTheFillsNotionalOff() throws Exception {
        S s = standalone(); // 300 at 170 and 200 at 172
        fillMarket(s.id() + "-E3", s.id(), "100", "171");
        assertEquals(0, new BigDecimal("102500").compareTo(order(s.id()).getNotional()));

        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", s.id(), s.e2(), null)).getStatus());

        assertEquals(0, new BigDecimal("68100").compareTo(order(s.id()).getNotional()), "less 200 x 172");
        assertEquals(0, new BigDecimal("170.25").compareTo(order(s.id()).getAvgPx()), "68,100 / 400");

        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", s.id(), s.e1(), null)).getStatus());
        assertEquals(200, postCommand(bustJson("ExecutionWhackCmd", s.id(), s.id() + "-E3", null)).getStatus());

        assertEquals(0, order(s.id()).getNotional().signum(), "nothing left, exactly");
        assertNull(order(s.id()).getAvgPx());
    }

    /** AC-2. */
    @Test
    void bustReopensAFilledOrder() throws Exception {
        String o = ack(createDefaultOrder("500"));
        fillMarket(o + "-F1", o, "500", "170");
        assertEquals(State.FILLED, order(o).getState());

        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", o, o + "-F1", null)).getStatus());

        Order reopened = order(o);
        assertEquals(State.LIVE, reopened.getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(reopened.getCumQty()));
        assertEquals(0, new BigDecimal("500").compareTo(reopened.getLeavesQty()));
        assertNull(reopened.getAvgPx());
    }

    /** AC-3. */
    @Test
    void bustOnACancelledOrderKeepsItCancelled() throws Exception {
        String o = ack(createDefaultOrder("500"));
        fillMarket(o + "-F1", o, "100", "170");
        appliedOk(venueCancel(o));
        assertEquals(State.CXL, order(o).getState());

        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", o, o + "-F1", null)).getStatus());

        Order cancelled = order(o);
        assertEquals(State.CXL, cancelled.getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(cancelled.getCumQty()));
        assertEquals(0, BigDecimal.ZERO.compareTo(cancelled.getLeavesQty()));
    }

    /** AC-4. */
    @Test
    void whackActsAsABust() throws Exception {
        S s = standalone();

        assertEquals(200, postCommand(bustJson("ExecutionWhackCmd", s.id(), s.e2(), null)).getStatus());

        Order o = order(s.id());
        assertEquals(0, new BigDecimal("300").compareTo(o.getCumQty()));
        assertEquals(0, new BigDecimal("170").compareTo(o.getAvgPx()));
        assertEquals(ExecutionStatus.BUSTED, execution(s.id(), s.e2()).getStatus());
        assertEquals(Event.EXEC_WHACK, lastEvent(s.id()).getEvent());
        org.example.common.model.msg.Execution record = awaitRecord("oms_executions",
                org.example.common.model.msg.Execution.class,
                r -> s.id().equals(r.getOrderId()) && "H".equals(r.getExecType()));
        assertEquals(s.e2(), record.getExecRefId());
    }

    /** AC-6: every refusal changes nothing. */
    @Test
    void refusalsChangeNothing() throws Exception {
        S s = standalone();
        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", s.id(), s.e1(), null)).getStatus());
        long version = order(s.id()).getTxNr();
        int eventCount = events(s.id()).size();

        for (String json : List.of(
                bustJson("ExecutionBustCmd", "ORD-UNKNOWN", s.e2(), null),
                bustJson("ExecutionBustCmd", s.id(), "E-UNKNOWN", null),
                bustJson("ExecutionBustCmd", null, s.e2(), null),
                bustJson("ExecutionBustCmd", s.id(), s.e1(), null),
                bustJson("ExecutionWhackCmd", s.id(), s.e1(), null),
                bustJson("ExecutionWhackCmd", "ORD-UNKNOWN", s.e2(), null),
                correctJson("ORD-UNKNOWN", s.e2(), "E-NEW", "10", "170"))) {
            MockHttpServletResponse response = postCommand(json);
            assertEquals(400, response.getStatus(), json + " -> " + response.getContentAsString());
            boolean missingOrderId = !json.contains("orderId");
            assertTrue(response.getContentAsString().contains(missingOrderId ? "validation" : "urn:oms:error:execution-refused"),
                    "a problem detail (D9): " + response.getContentAsString());
        }

        assertEquals(version, order(s.id()).getTxNr());
        assertEquals(ExecutionStatus.APPLIED, execution(s.id(), s.e2()).getStatus());
        assertEquals(eventCount, events(s.id()).size(), "no event, so nothing staged: the appender stages only with an event");
        assertEquals(1, events(s.id()).stream().filter(e -> e.getEvent() == Event.EXEC_BUST).count());
    }

    /** AC-7. */
    @Test
    void redeliveredCommandIsADuplicate() throws Exception {
        S s = standalone();
        String k = "K-" + java.util.UUID.randomUUID();
        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", s.id(), s.e1(), k)).getStatus());

        MockHttpServletResponse again = postCommand(bustJson("ExecutionBustCmd", s.id(), s.e2(), k));

        assertEquals(409, again.getStatus(), again.getContentAsString());
        assertTrue(again.getContentAsString().contains("duplicate-command"), again.getContentAsString());
        assertEquals(1, events(s.id()).stream().filter(e -> e.getEvent() == Event.EXEC_BUST).count());
        assertEquals(ExecutionStatus.APPLIED, execution(s.id(), s.e2()).getStatus());
    }

    /** AC-10. */
    @Test
    void replayAndExecutionsAt() throws Exception {
        S s = standalone();
        long before = order(s.id()).getTxNr();
        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", s.id(), s.e1(), null)).getStatus());
        long after = order(s.id()).getTxNr();

        assertReplayEquals(order(s.id()), replay.replay(s.id()).orElseThrow());
        assertEquals(0, order(s.id()).getAvgPx().compareTo(replay.replay(s.id()).orElseThrow().getAvgPx()));
        assertTrue(replay.isContiguous(s.id()));
        List<String> atBefore = replay.executionsAt(s.id(), before).stream().map(Execution::getExecId).toList();
        List<String> atAfter = replay.executionsAt(s.id(), after).stream().map(Execution::getExecId).toList();
        assertTrue(atBefore.contains(s.e1()), atBefore.toString());
        assertTrue(!atAfter.contains(s.e1()) && atAfter.contains(s.e2()), atAfter.toString());
    }
}
