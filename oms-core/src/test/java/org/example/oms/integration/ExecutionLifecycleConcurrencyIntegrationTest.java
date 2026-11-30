package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.example.oms.model.OrderEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0030 AC-9: a bust and a new fill on one order at once are serialised by the root lock. Both
 * apply, the quantities add up, versions stay contiguous, and nothing fails on a concurrency conflict.
 */
class ExecutionLifecycleConcurrencyIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired JdbcTemplate jdbc;

    @Test
    void bustAndFillAtOnce() throws Exception {
        for (int round = 0; round < 5; round++) {
            String s = ack(createDefaultOrder("1000"));
            fillMarket(s + "-E1", s, "300", "170");
            fillMarket(s + "-E2", s, "200", "172");

            List<Integer> statuses = together(
                    () -> postCommand(bustJson("ExecutionBustCmd", s, s + "-E1", null)).getStatus(),
                    () -> postFill(s + "-E3", s, "100", null, "171", TREE_INSTRUMENT));

            String context = "round " + round + ": " + statuses;
            assertEquals(List.of(200, 201), statuses, context);
            assertEquals(0, new BigDecimal("300").compareTo(order(s).getCumQty()), context);
            assertEquals(0, new BigDecimal("700").compareTo(order(s).getLeavesQty()), context);
            BigDecimal avgPx = new BigDecimal("51500").divide(new BigDecimal("300"), 8, java.math.RoundingMode.HALF_EVEN); // 200×172 + 100×171
            assertEquals(0, avgPx.compareTo(order(s).getAvgPx()), "avgPx " + order(s).getAvgPx() + "; " + context);
            List<OrderEvent> events = events(s);
            for (int i = 0; i < events.size(); i++) {
                assertEquals(i + 1, events.get(i).getVersion(), "contiguous versions; " + context);
            }
            assertEquals(0, jdbc.queryForObject(
                    "select count(*) from command_log where order_id = ? and outcome = 'FAILED'", Integer.class, s),
                    "no command failed on a concurrency conflict; " + context);
        }
    }

    /** Runs all at once, released together, and returns their results in order. */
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
