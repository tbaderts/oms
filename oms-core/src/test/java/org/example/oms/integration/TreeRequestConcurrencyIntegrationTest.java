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

import org.example.common.model.CancelState;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.service.command.CommandDispatch;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0023 AC-12: with a client cancel fanned out, the venue's answers for both market orders and a
 * fill of one arrive at once. The root lock serialises them, so exactly one answer resolves the client,
 * its quantities add up, its versions are contiguous, and nothing fails on a concurrency conflict.
 */
class TreeRequestConcurrencyIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired JdbcTemplate jdbc;

    @Test
    void concurrentAnswersResolveOnce() throws Exception {
        for (int round = 0; round < 5; round++) {
            String c = createClientOrder("1000");
            String m1 = ack(placed(c, "400"));
            String m2 = ack(placed(c, "300"));
            appliedOk(cancelRequest(c));
            String fillId = m1 + "-F" + round;

            List<Object> outcomes = together(
                    () -> venueCancel(m1),
                    () -> venueCancel(m2),
                    () -> postFill(fillId, m1, "50", null, "170", TREE_INSTRUMENT));

            String context = "round " + round + ": " + outcomes;
            assertTrue(outcomes.get(0) instanceof CommandDispatch.Applied, context);
            assertTrue(outcomes.get(1) instanceof CommandDispatch.Applied, context);
            int fillStatus = (Integer) outcomes.get(2);
            assertTrue(fillStatus == 201 || (fillStatus >= 400 && fillStatus < 500),
                    "the fill is booked, or refused because M1 is already cancelled; " + context);

            Order client = order(c);
            Order first = order(m1);
            Order second = order(m2);
            assertEquals(State.CXL, client.getState(), context);
            assertEquals(CancelState.CXL, client.getCancelState(), context);
            assertEquals(0, BigDecimal.ZERO.compareTo(client.getLeavesQty()), context);
            BigDecimal filled = first.getCumQty().add(second.getCumQty());
            assertEquals(0, filled.compareTo(fillStatus == 201 ? new BigDecimal("50") : BigDecimal.ZERO), context);
            assertEquals(0, filled.compareTo(client.getCumQty()), "the client's executed quantity is its market orders'; " + context);
            assertEquals(0, filled.compareTo(client.getPlaceQty()), "only the executed stays placed; " + context);

            List<OrderEvent> events = events(c);
            assertEquals(1, events.stream().filter(e -> e.getEvent() == Event.CXL).count(), "resolved once; " + context);
            for (int i = 0; i < events.size(); i++) {
                assertEquals(i + 1, events.get(i).getVersion(), "contiguous versions; " + context);
            }
            assertEquals(0, jdbc.queryForObject(
                    "select count(*) from command_log where order_id in (?, ?, ?) and outcome = 'FAILED'",
                    Integer.class, c, m1, m2), "no command failed on a concurrency conflict; " + context);
        }
    }

    /** Runs all at once, released together, and returns their results in order. */
    @SafeVarargs
    private static List<Object> together(Callable<?>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (Callable<?> call : calls) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return call.call();
                }));
            }
            go.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<?> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
