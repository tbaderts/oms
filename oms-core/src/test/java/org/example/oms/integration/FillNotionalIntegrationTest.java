package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.ExecutionBustCmd;
import org.example.common.model.cmd.ExecutionCorrectCmd;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.Leg;
import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.model.cmd.Side;
import org.example.common.model.cmd.TimeInForce;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.OrderReplayService;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.example.oms.service.command.CommandOrigin;
import org.example.oms.service.execution.Notional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0143: the running notional on the order. A fill adds to it without reading earlier fills, a
 * repeated fill leaves it, and replay rebuilds it, from snapshots written before the field too.
 */
class FillNotionalIntegrationTest extends AbstractSqlCountingIntegrationTest {

    private static final String SUMS = ".*\\bsum\\s*\\(.*";

    @Autowired CommandDispatcher dispatcher;
    @Autowired OrderRepository orderRepository;
    @Autowired ExecutionRepository executionRepository;
    @Autowired OrderReplayService replay;
    @Autowired JdbcTemplate jdbc;

    /** AC-2. */
    @Test
    void fillsAddToTheRunningNotional() {
        String orderId = live(create("1000", null));
        String[][] fills = {{"100", "10.00", "1000.00"}, {"50", "10.10", "1505.00"}, {"25", "9.95", "1753.75"}};
        for (int i = 0; i < fills.length; i++) {
            fill(orderId, "E" + i, fills[i][0], fills[i][1]);

            Order order = order(orderId);
            assertThat(order.getNotional()).isEqualByComparingTo(fills[i][2]);
            assertThat(order.getAvgPx()).isEqualByComparingTo(Notional.avgPx(new BigDecimal(fills[i][2]), order.getCumQty()));
        }
    }

    /** AC-1, for a standalone market order and for a market order under a client order. */
    @Test
    void the201stFillCostsWhatTheSecondCosts() {
        String standalone = live(create("1000", null));
        String client = create("1000", Leg.CLI);
        String market = live(place(client, "1000"));
        for (String orderId : List.of(standalone, market)) {
            fill(orderId, "E1", "1", "170");
            long second = statementsOfFill(orderId, "E2");
            for (int i = 3; i <= 200; i++) {
                fill(orderId, "E" + i, "1", "170");
            }

            assertThat(statementsOfFill(orderId, "E201")).as("statements of the 201st fill of " + orderId).isEqualTo(second);
            assertThat(SqlCounter.statements(SUMS)).as("sums during the 201st fill").isZero();
        }
        assertThat(order(client).getNotional()).isEqualByComparingTo("34170");
    }

    /** AC-6. */
    @Test
    void aRepeatedFillLeavesTheNotional() {
        String client = create("1000", Leg.CLI);
        String market = live(place(client, "400"));
        fill(market, "E1", "100", "170");
        long marketVersion = order(market).getTxNr();
        long clientVersion = order(client).getTxNr();

        CommandDispatch again = dispatch(fillCmd(market, "E1", "100", "170"));

        assertThat(again).isInstanceOfSatisfying(CommandDispatch.Refused.class, refused -> assertThat(refused.isRepeat()).isTrue());
        assertThat(order(market).getNotional()).isEqualByComparingTo("17000");
        assertThat(order(client).getNotional()).isEqualByComparingTo("17000");
        assertThat(order(market).getTxNr()).isEqualTo(marketVersion);
        assertThat(order(client).getTxNr()).isEqualTo(clientVersion);
    }

    /** AC-8. */
    @Test
    void replayEqualsTheStoredNotional() {
        Tree tree = treeWithABustAndACorrection();

        for (String orderId : tree.all()) {
            Order row = order(orderId);
            assertThat(row.getNotional()).as(orderId).isPositive();
            assertThat(replay.replay(orderId).orElseThrow().getNotional()).as(orderId).isEqualByComparingTo(row.getNotional());
        }
    }

    /** AC-8 for orders from before this change, whose snapshots do not carry the field. */
    @Test
    void aSnapshotWithoutANotionalReplaysWithItsExecutions() {
        Tree tree = treeWithABustAndACorrection();
        for (String orderId : tree.all()) {
            long latest = order(orderId).getTxNr();
            List<BigDecimal> stored = java.util.stream.LongStream.rangeClosed(1, latest)
                    .mapToObj(version -> replay.replayAt(orderId, version).orElseThrow().getNotional()).toList();
            assertThat(java.util.Set.copyOf(stored)).as("steps to tell apart: " + stored).hasSizeGreaterThan(2);
            jdbc.update("update order_events set order_snapshot = order_snapshot - 'notional' where order_id = ?", orderId);

            assertThat(replay.replay(orderId).orElseThrow().getNotional()).as(orderId).isEqualByComparingTo(order(orderId).getNotional());
            for (long version = 1; version <= latest; version++) {
                assertThat(replay.replayAt(orderId, version).orElseThrow().getNotional()).as(orderId + " at version " + version)
                        .isEqualByComparingTo(stored.get((int) version - 1));
            }
            assertThat(replay.executionsAt(orderId, latest).stream().map(FillNotionalIntegrationTest::notional).reduce(BigDecimal.ZERO, BigDecimal::add))
                    .as("the market order's own executions").isEqualByComparingTo(orderId.equals(tree.client()) ? BigDecimal.ZERO : order(orderId).getNotional());
        }
    }

    /** A legacy fill whose order version could not be told counts, as in the backfill (changelog 011). */
    @Test
    void aLegacyFillWithoutAVersionCountsInReplay() {
        String orderId = live(create("1000", null));
        fill(orderId, "E1", "100", "10.00");
        fill(orderId, "E2", "50", "10.10");
        jdbc.update("update order_events set order_snapshot = order_snapshot - 'notional' where order_id = ?", orderId);
        jdbc.update("update executions set order_version = null where order_id = ? and execid = 'E1'", orderId);

        assertThat(replay.replay(orderId).orElseThrow().getNotional()).isEqualByComparingTo("1505");
    }

    // --- helpers -------------------------------------------------------------------------------

    private record Tree(String client, String m1, String m2) {
        List<String> all() {
            return List.of(client, m1, m2);
        }
    }

    /** M1: E1 100 at 10, E2 50 at 10.10 (busted), E3 25 at 9.95; M2: E1 200 at 11, corrected to 150 at 11.05. */
    private Tree treeWithABustAndACorrection() {
        String client = create("1000", Leg.CLI);
        String m1 = live(place(client, "400"));
        String m2 = live(place(client, "300"));
        fill(m1, "E1", "100", "10.00");
        fill(m2, "E1", "200", "11.00");
        fill(m1, "E2", "50", "10.10");
        applied(new ExecutionBustCmd().type("ExecutionBustCmd").orderId(m1).executionId("E2"));
        applied(new ExecutionCorrectCmd().type("ExecutionCorrectCmd").orderId(m2).execRefId("E1").execId("E1-C")
                .lastQty(new BigDecimal("150")).lastPx(new BigDecimal("11.05")));
        fill(m1, "E3", "25", "9.95");
        return new Tree(client, m1, m2);
    }

    private static BigDecimal notional(Execution execution) {
        return execution.getLastQty().multiply(execution.getLastPx());
    }

    /** The statements of one fill of 1 at 170; sequence calls depend on the id pools, not on the order. */
    private long statementsOfFill(String orderId, String execId) {
        SqlCounter.reset();
        fill(orderId, execId, "1", "170");
        return SqlCounter.statements(".*") - SqlCounter.statements(".*nextval.*");
    }

    private Order order(String orderId) {
        return orderRepository.findByOrderId(orderId).orElseThrow();
    }

    private String create(String qty, Leg leg) {
        return applied(new OrderCreateCmd().type("OrderCreateCmd").order(new org.example.common.model.cmd.Order()
                .clOrdId("CL-" + UUID.randomUUID()).sessionId("SES-NOTIONAL").account("ACC-PRJ").symbol("AAPL").leg(leg)
                .side(Side.BUY).ordType(OrdType.LIMIT).price(new BigDecimal("170")).orderQty(new BigDecimal(qty))
                .timeInForce(TimeInForce.DAY))).orderId();
    }

    private String place(String clientId, String qty) {
        return applied(new OrderPlaceCmd().type("OrderPlaceCmd").orderId(clientId).orderQty(new BigDecimal(qty))
                .commandId(UUID.randomUUID().toString())).resultId();
    }

    private String live(String orderId) {
        applied(new OrderAcceptCmd().type("OrderAcceptCmd").orderId(orderId));
        return orderId;
    }

    private void fill(String orderId, String execId, String qty, String px) {
        applied(fillCmd(orderId, execId, qty, px));
    }

    private static ExecutionCreateCmd fillCmd(String orderId, String execId, String qty, String px) {
        return new ExecutionCreateCmd().type("ExecutionCreateCmd").execution(new org.example.common.model.cmd.Execution()
                .symbol("AAPL").orderId(orderId).execId(execId).lastQty(new BigDecimal(qty)).lastPx(new BigDecimal(px)).execType("F"));
    }

    private CommandDispatch.Applied applied(Command command) {
        CommandDispatch outcome = dispatch(command);
        assertThat(outcome).isInstanceOf(CommandDispatch.Applied.class);
        return (CommandDispatch.Applied) outcome;
    }

    private CommandDispatch dispatch(Command command) {
        return dispatcher.dispatch(command, CommandOrigin.rest(null, Instant.now()));
    }
}
