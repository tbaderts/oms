package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntFunction;

import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.persistence.EntityManager;

/**
 * SPEC-0047 AC-6: orders and executions draw ids in blocks. Sixty rows of each cost at most two
 * sequence calls per sequence, and every id is unique. Events are numbered one at a time (SPEC-0190),
 * so that their ids follow the order of the commits.
 *
 * <p>Runs in its own database with Kafka off. Sequence calls are counted by {@link SqlCounter}.
 */
class PooledSequenceIntegrationTest extends AbstractSqlCountingIntegrationTest {

    @Autowired EntityManager entityManager;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired JdbcTemplate jdbc;

    @Test
    void sixtyRowsCostAtMostTwoSequenceCalls() {
        String run = UUID.randomUUID().toString().substring(0, 8);
        Map<String, IntFunction<Object>> entities = Map.of(
                "order_seq", i -> Order.builder()
                        .orderId("ORD-" + run + "-" + i).clOrdId("CL-" + run + "-" + i).sessionId("SES-POOL")
                        .state(State.NEW).version(0).build(),
                "execution_seq", i -> Execution.builder()
                        .orderId("ORD-" + run).execId("E-" + run + "-" + i)
                        .lastQty(BigDecimal.ONE).lastPx(BigDecimal.TEN).build());

        for (Map.Entry<String, IntFunction<Object>> entity : entities.entrySet()) {
            SqlCounter.reset();
            List<Object> saved = new ArrayList<>();
            transactionTemplate.executeWithoutResult(status -> {
                for (int i = 0; i < 60; i++) {
                    Object row = entity.getValue().apply(i);
                    entityManager.persist(row);
                    saved.add(row);
                }
            });

            String sequence = entity.getKey();
            assertTrue(SqlCounter.nextvals(sequence) <= 2,
                    "60 rows cost " + SqlCounter.nextvals(sequence) + " calls to " + sequence + ", at most 2 allowed");
            List<Long> ids = saved.stream().map(PooledSequenceIntegrationTest::idOf).toList();
            assertEquals(60, new HashSet<>(ids).size(), "every id from " + sequence + " is unique");
            // pooled-lo: the value a call returns is the low end of its block. Sixty rows cross a block
            // boundary, so the sequence now stands at the low end of the block holding the last id:
            // within 50 below it. A high-end optimizer would leave it at or above the last id. This
            // holds whatever ids the world's other class drew before (SPEC-0113).
            long last = jdbc.queryForObject("select last_value from " + sequence, Long.class);
            long first = ids.stream().mapToLong(Long::longValue).min().orElseThrow();
            long max = ids.stream().mapToLong(Long::longValue).max().orElseThrow();
            assertEquals(59, max - first, sequence + ": the ids are one contiguous run");
            assertTrue(last <= max && last > max - 50,
                    sequence + ": stands at " + last + ", the low end of the block holding the last id " + max);
            if (last == max) {
                // The one case a high-end optimizer would also fit: its block would now be used up,
                // while a pooled-lo block opened at the last id still has room for the next row.
                SqlCounter.reset();
                transactionTemplate.executeWithoutResult(status -> entityManager.persist(entity.getValue().apply(60)));
                assertEquals(0, SqlCounter.nextvals(sequence), sequence + ": the block opened at " + last + " has room");
            }
        }
    }

    /** SPEC-0190 AC-3: no instance holds event ids back, so the next event of any instance gets a higher one. */
    @Test
    void eachEventDrawsItsOwnId() {
        String run = UUID.randomUUID().toString().substring(0, 8);
        SqlCounter.reset();
        List<OrderEvent> saved = new ArrayList<>();
        transactionTemplate.executeWithoutResult(status -> {
            for (int i = 0; i < 3; i++) {
                OrderEvent event = OrderEvent.builder().orderId("ORD-" + run + "-" + i).version(1).event(Event.NEW_ORDER)
                        .timeStamp(Instant.now()).build();
                entityManager.persist(event);
                saved.add(event);
            }
        });

        assertEquals(3, SqlCounter.nextvals("order_event_seq"), "one sequence call per event");
        long last = jdbc.queryForObject("select last_value from order_event_seq", Long.class);
        assertEquals(List.of(last - 2, last - 1, last), saved.stream().map(OrderEvent::getId).toList(),
                "the sequence stands at the last id: none is held back");
    }

    private static Long idOf(Object entity) {
        return switch (entity) {
            case Order order -> order.getId();
            case Execution execution -> execution.getId();
            default -> throw new IllegalArgumentException(String.valueOf(entity));
        };
    }
}
