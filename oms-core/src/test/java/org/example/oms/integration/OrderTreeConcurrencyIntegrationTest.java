package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.oms.model.OrderEvent;
import org.example.oms.service.command.CommandDispatch;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0022 AC-10: the root lock serialises every write to a tree. Two placements cannot both take the
 * last unplaced quantity, and fills on two market orders at once both reach the client order, in
 * contiguous versions, without a concurrency failure.
 */
class OrderTreeConcurrencyIntegrationTest extends AbstractOrderTreeIntegrationTest {

    private static final String INSTRUMENT = "\"symbol\":\"AAPL\",\"securityId\":\"US0378331005\",";

    @Autowired JdbcTemplate jdbc;

    @Test
    void concurrentPlacementsCannotOverPlace() throws Exception {
        for (int round = 0; round < 5; round++) {
            String client = createClientOrder("1000");
            placed(client, "400");

            List<CommandDispatch> outcomes = together(
                    () -> place(client, "600"),
                    () -> place(client, "600"));

            long applied = outcomes.stream().filter(o -> o instanceof CommandDispatch.Applied).count();
            long refused = outcomes.stream()
                    .filter(o -> o instanceof CommandDispatch.Refused r && r.reason().contains("unplaced quantity"))
                    .count();
            assertEquals(1, applied, "round " + round + ": " + outcomes);
            assertEquals(1, refused, "round " + round + ": " + outcomes);
            assertEquals(0, new BigDecimal("1000").compareTo(order(client).getPlaceQty()));
            assertEquals(2, jdbc.queryForObject("select count(*) from orders where parent_order_id = ?", Integer.class, client));
        }
    }

    @Test
    void concurrentChildFillsSumOnClient() throws Exception {
        String client = createClientOrder("1000");
        String m1 = live(placed(client, "500"));
        String m2 = live(placed(client, "500"));

        for (int round = 0; round < 5; round++) {
            int r = round;
            List<Integer> statuses = together(
                    () -> postFill(m1 + "-F" + r, m1, "100", null, "170", INSTRUMENT),
                    () -> postFill(m2 + "-F" + r, m2, "100", null, "172", INSTRUMENT));
            assertEquals(List.of(201, 201), statuses, "round " + round);
        }

        assertEquals(0, new BigDecimal("1000").compareTo(order(client).getCumQty()), "every fill reached the client");
        assertEquals(0, new BigDecimal("171").compareTo(order(client).getAvgPx()));
        List<OrderEvent> events = events(client);
        for (int i = 0; i < events.size(); i++) {
            assertEquals(i + 1, events.get(i).getVersion(), "contiguous versions");
        }
        assertEquals(0, jdbc.queryForObject(
                "select count(*) from command_log where order_id in (?, ?, ?) and outcome = 'FAILED'", Integer.class, client, m1, m2),
                "no command failed on a concurrency conflict");
    }

    private String live(String marketId) {
        assertTrue(dispatch(new OrderAcceptCmd().orderId(marketId).type("OrderAcceptCmd")) instanceof CommandDispatch.Applied);
        return marketId;
    }

    /** Runs both at once, released together, and returns their results in order. */
    @SafeVarargs
    private static <T> List<T> together(Callable<T>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> call : calls) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return call.call();
                }));
            }
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
