package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Collectors;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.example.common.model.msg.OrderExecution;
import org.example.oms.model.OrderExecutionProjectionRow;
import org.example.oms.repository.OrderExecutionProjectionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * SPEC-0020 AC-6: a projection rebuilt from order_events and executions holds the same rows it held
 * before, including a fill whose event was stored without its command (REST fills before SPEC-0018),
 * and the rebuild publishes nothing.
 */
class ProjectionRebuildIntegrationTest extends AbstractFillFlowIntegrationTest {

    @Autowired private OrderExecutionProjectionRepository viewRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private ConsumerFactory<Object, Object> consumerFactory;

    @Test
    void rebuild_reproducesTheViewWithoutPublishing() throws Exception {
        String orderA = createLiveOrder();
        String orderB = createLiveOrder();
        assertEquals(201, postFill(orderA + "-1", orderA, "10", "2026-10-31T10:00:00Z"));
        assertEquals(201, postFill(orderA + "-2", orderA, "20", null));
        assertEquals(201, postFill(orderB + "-1", orderB, "30", "2026-10-31T11:00:00Z"));
        List<String> orders = List.of(orderA, orderB);
        assertEquals(3, consumeOrderExecutions(orders, 3).size(), "all three fills published");
        Map<String, List<Object>> before = rows(orders);
        assertEquals(3, before.size());

        // The second fill of A as a REST fill recorded before SPEC-0018: no stored command.
        assertEquals(1, jdbcTemplate.update(
                "update order_events set transaction = null where order_id = ? and version = 4", orderA));

        long rebuildsBefore = rebuildTimerCount();
        mockMvc().perform(post("/actuator/projections/order_execution/rebuild"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projection").value("order_execution"))
                .andExpect(jsonPath("$.rows").value((int) viewRepository.count()));

        assertEquals(before, rows(orders), "the rebuilt rows equal the projected ones");
        assertEquals(rebuildsBefore + 1, rebuildTimerCount(), "the rebuild is timed under the projection's name (SPEC-0045)");

        // A later fill on each order is published after anything the rebuild could have staged, on
        // the same partitions; only the three fills and the two sentinels may be on the topic.
        assertEquals(201, postFill(orderA + "-S", orderA, "10", null));
        assertEquals(201, postFill(orderB + "-S", orderB, "10", null));
        List<String> published = consumeOrderExecutions(orders, 5).stream().map(OrderExecution::getExecId).sorted().toList();
        assertEquals(
                List.of(orderA + "-1", orderA + "-2", orderA + "-S", orderB + "-1", orderB + "-S").stream().sorted().toList(),
                published,
                "the rebuild published nothing");
    }

    /** SPEC-0030 AC-10: busts and corrections are replayed too, so a rebuild equals the live projection. */
    @Test
    void rebuildIncludesBustsAndCorrections() throws Exception {
        String order = createLiveOrder();
        assertEquals(201, postFill(order + "-1", order, "10", null));
        assertEquals(201, postFill(order + "-2", order, "20", null));
        assertEquals(201, postFill(order + "-3", order, "30", null));
        assertEquals(200, command(AbstractOrderTreeIntegrationTest.bustJson("ExecutionBustCmd", order, order + "-1", null)));
        assertEquals(200, command(AbstractOrderTreeIntegrationTest.correctJson(order, order + "-2", order + "-2-C", "15", "171")));
        Map<String, List<Object>> live = rows(List.of(order));
        assertEquals(4, live.size(), "three fills, the bust updating the first, and the correcting execution");

        mockMvc().perform(post("/actuator/projections/order_execution/rebuild")).andExpect(status().isOk());

        assertEquals(live, rows(List.of(order)), "the rebuilt rows equal the live ones");
    }

    private int command(String json) throws Exception {
        return mockMvc().perform(post("/api/command/execute")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(json))
                .andReturn().getResponse().getStatus();
    }

    /**
     * SPEC-0052: a rebuild runs in place. Rows it reproduces keep their ids, so the archive replica
     * receives them as updates; a row no fill reproduces is deleted.
     */
    @Test
    void rebuild_keepsRowIdsAndRemovesRowsNoFillReproduces() throws Exception {
        String order = createLiveOrder();
        assertEquals(201, postFill(order + "-1", order, "10", null));
        assertEquals(201, postFill(order + "-2", order, "20", null));
        List<Long> idsBefore = jdbcTemplate.queryForList(
                "select id from order_execution_projection where order_id = ? order by id", Long.class, order);
        assertEquals(2, idsBefore.size());
        // an orphan: a copy of one row under an execution no fill names, with an id of its own
        String columns = String.join(", ", jdbcTemplate.queryForList(
                "select column_name from information_schema.columns where table_name = 'order_execution_projection' "
                        + "and column_name not in ('id', 'execid') order by ordinal_position", String.class));
        long orphanId = -Math.abs(UUID.randomUUID().getMostSignificantBits() % 1_000_000_000L) - 1;
        assertEquals(1, jdbcTemplate.update("insert into order_execution_projection (id, execid, " + columns + ") "
                + "select ?, ?, " + columns + " from order_execution_projection where id = ?", orphanId, order + "-ORPHAN", idsBefore.get(0)));

        mockMvc().perform(post("/actuator/projections/order_execution/rebuild")).andExpect(status().isOk());

        assertEquals(idsBefore, jdbcTemplate.queryForList(
                "select id from order_execution_projection where order_id = ? order by id", Long.class, order), "rebuilt in place");
        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from order_execution_projection where id = ?", Integer.class, orphanId), "the orphan is gone");
    }

    /** A fill event without its execution fails the rebuild, which rolls back: the view is as before. */
    @Test
    void unmatchedFillEvent_failsAndLeavesTheViewUnchanged() throws Exception {
        String orderId = createLiveOrder();
        String execId = orderId + "-LOST";
        assertEquals(201, postFill(execId, orderId, "10", "2026-10-31T12:00:00Z"));
        org.example.common.model.Execution lost = executionRepository.findAll().stream()
                .filter(e -> execId.equals(e.getExecId()))
                .findFirst()
                .orElseThrow();
        long rowsBefore = viewRepository.count();
        Map<String, List<Object>> before = rows(List.of(orderId));
        executionRepository.delete(lost);
        try {
            mockMvc().perform(post("/actuator/projections/order_execution/rebuild"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString(orderId)));

            assertEquals(rowsBefore, viewRepository.count(), "the cleared rows are back after the rollback");
            assertEquals(before, rows(List.of(orderId)));
        } finally {
            // Later rebuilds in this shared database need every fill event to have its execution.
            executionRepository.save(lost.toBuilder().id(null).build());
        }
    }

    /**
     * SPEC-0044 AC-12: fills are matched to their executions by order_events.exec_id only. A fill event
     * without one fails the rebuild, naming the order and the event version, and the view stays as it
     * was. Before SPEC-0044 the stored command, or the position, would have matched it.
     */
    @Test
    void fillEventWithoutExecId_failsNamingOrderAndVersion() throws Exception {
        String orderId = createLiveOrder();
        String execId = orderId + "-NOID";
        assertEquals(201, postFill(execId, orderId, "10", "2026-11-07T12:00:00Z"));
        long version = jdbcTemplate.queryForObject(
                "select version from order_events where order_id = ? and exec_id = ?", Long.class, orderId, execId);
        long rowsBefore = viewRepository.count();
        Map<String, List<Object>> before = rows(List.of(orderId));
        jdbcTemplate.update("update order_events set exec_id = null where order_id = ? and version = ?", orderId, version);
        try {
            mockMvc().perform(post("/actuator/projections/order_execution/rebuild"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString(orderId)))
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("v" + version)));

            assertEquals(rowsBefore, viewRepository.count(), "the cleared rows are back after the rollback");
            assertEquals(before, rows(List.of(orderId)));
        } finally {
            // Later rebuilds in this shared database need every fill event to name its execution.
            jdbcTemplate.update("update order_events set exec_id = ? where order_id = ? and version = ?", execId, orderId, version);
        }
    }

    @Test
    void unknownAction_is400() throws Exception {
        mockMvc().perform(post("/actuator/projections/order_execution/refresh")).andExpect(status().isBadRequest());
    }

    @Test
    void unknownProjection_is404() throws Exception {
        mockMvc().perform(post("/actuator/projections/no_such_view/rebuild")).andExpect(status().isNotFound());
    }

    /** SPEC-0045 AC-4: the projection is selected by its name, no longer by its former table name. */
    @Test
    void oldProjectionName_is404() throws Exception {
        mockMvc().perform(post("/actuator/projections/order_execution_view/rebuild"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("Unknown projection: order_execution_view"));
    }

    private long rebuildTimerCount() {
        Timer timer = meterRegistry.find("oms.projection.rebuild").tag("projection", "order_execution").timer();
        return timer == null ? 0 : timer.count();
    }

    /** The orders' view rows by (orderId, execId), every column except the surrogate id and projectedAt. */
    private Map<String, List<Object>> rows(List<String> orders) {
        return viewRepository.findAll().stream()
                .filter(v -> orders.contains(v.getOrderId()))
                .collect(Collectors.toMap(v -> v.getOrderId() + "/" + v.getExecId(), ProjectionRebuildIntegrationTest::columns));
    }

    private static List<Object> columns(OrderExecutionProjectionRow v) {
        return java.util.Arrays.asList(
                v.getOrderId(), v.getExecId(), v.getRootOrderId(), v.getParentOrderId(), v.getLeg(), v.getClOrdId(),
                v.getSessionId(), v.getAccount(), v.getSide(), v.getSymbol(), v.getSecurityId(), v.getOrdType(),
                plain(v.getPrice()), plain(v.getOrderQty()), v.getSettlCurrency(), v.getExDestination(),
                plain(v.getLastQty()), plain(v.getLastPx()), v.getExecType(), v.getLastCapacity(), v.getLastMkt(),
                v.getTransactTime(), plain(v.getCumQty()), plain(v.getLeavesQty()), plain(v.getAvgPx()), v.getState(),
                v.getOrderVersion(), v.getTradeDate());
    }

    private static Object plain(java.math.BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    private List<OrderExecution> consumeOrderExecutions(List<String> orders, int expected) {
        Properties fromStart = TestCommands.avroValues();
        fromStart.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<OrderExecution> records = new ArrayList<>();
        try (Consumer<Object, Object> consumer =
                consumerFactory.createConsumer("it-" + UUID.randomUUID(), null, null, fromStart)) {
            consumer.subscribe(List.of("oms_order_executions"));
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (records.size() < expected && System.nanoTime() < deadline) {
                for (ConsumerRecord<Object, Object> r : consumer.poll(Duration.ofMillis(200))) {
                    if (r.value() instanceof OrderExecution oe && orders.contains(oe.getOrderId())) {
                        records.add(oe);
                    }
                }
            }
            // Read on briefly after reaching the count, so an extra record would be seen too.
            long settle = System.nanoTime() + Duration.ofSeconds(1).toNanos();
            while (System.nanoTime() < settle) {
                for (ConsumerRecord<Object, Object> r : consumer.poll(Duration.ofMillis(200))) {
                    if (r.value() instanceof OrderExecution oe && orders.contains(oe.getOrderId())) {
                        records.add(oe);
                    }
                }
            }
        }
        assertTrue(records.size() >= expected, "expected at least " + expected + " records, got " + records.size());
        return records;
    }
}
