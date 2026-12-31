package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.omslab.core.model.OutboxMessage;
import org.omslab.core.repository.OutboxRepository;
import org.omslab.core.service.OutboxRelay;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * SPEC-0139 AC-1 … AC-4: the SLA timers say what they measure. {@code time_to_ack} runs from receipt
 * to the commit of the create and is recorded only for a create that commits;
 * {@code oms_processing_time} runs to the broker's acknowledgement of the order's creation; and
 * {@code oms.outbox.dwell} measures each row's wait in the outbox.
 *
 * <p>Each check compares a timer's count and total before and after one action, so earlier
 * recordings of the shared registry cannot satisfy it. The relay is paused with {@link OutboxRelay#stop}
 * as in {@code PointerOutboxIntegrationTest}; in the default world this context is the relay leader.
 */
class SlaTimerIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final String TIME_TO_ACK = "oms.order.time_to_ack";
    private static final String PROCESSING = "oms.order.oms_processing_time";
    private static final String DWELL = "oms.outbox.dwell";

    @Autowired MeterRegistry meterRegistry;
    @Autowired JdbcTemplate jdbc;
    @Autowired OutboxRelay relay;
    @Autowired OutboxRepository outboxRepository;

    /**
     * AC-1: the insert is inside the measured interval: an insert delayed by 200 ms shows in the value.
     * A first create warms the path, so its start-up cost cannot pass for the delay.
     */
    @Test
    void timeToAckIncludesTheInsertAndCommit() throws Exception {
        assertEquals(201, create("CL-SLA-WARM-" + UUID.randomUUID(), null).getStatus());
        String prefix = "CL-SLA-SLOW-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.execute("create or replace function sla_test_slow_insert() returns trigger language plpgsql as $$ "
                + "begin if new.cl_ord_id like 'CL-SLA-SLOW-%' then perform pg_sleep(0.2); end if; return new; end $$");
        jdbc.execute("create trigger sla_test_slow_insert before insert on orders for each row "
                + "execute function sla_test_slow_insert()");
        try {
            Totals before = totals(TIME_TO_ACK, null);

            assertEquals(201, create(prefix + "-1", null).getStatus());

            Totals after = totals(TIME_TO_ACK, null);
            assertEquals(1, after.count() - before.count(), "one time_to_ack for one committed create");
            double millis = after.totalMillis() - before.totalMillis();
            assertTrue(millis >= 200, "time_to_ack includes the 200 ms insert: " + millis + " ms");
        } finally {
            jdbc.execute("drop trigger if exists sla_test_slow_insert on orders");
            jdbc.execute("drop function if exists sla_test_slow_insert()");
        }
    }

    /** AC-2: a create refused at flush as a duplicate rolls back and records neither timer. */
    @Test
    void rolledBackCreateRecordsNothing() throws Exception {
        String clOrdId = "CL-SLA-DUP-" + UUID.randomUUID();
        assertEquals(201, create(clOrdId, null).getStatus());
        awaitUntil(() -> totals(PROCESSING, null).count() > 0, "the first create published");
        awaitPublished();
        Totals ackBefore = totals(TIME_TO_ACK, null);
        Totals processingBefore = totals(PROCESSING, null);

        MockHttpServletResponse duplicate = create(clOrdId, null);

        assertTrue(duplicate.getStatus() >= 400, duplicate.getContentAsString());
        assertTrue(duplicate.getContentAsString().contains("Duplicate order"), duplicate.getContentAsString());
        TimeUnit.MILLISECONDS.sleep(500); // a relay drain, had anything been staged
        assertEquals(ackBefore.count(), totals(TIME_TO_ACK, null).count(), "no time_to_ack for a rolled-back create");
        assertEquals(processingBefore.count(), totals(PROCESSING, null).count(), "no processing time either");
    }

    /**
     * AC-3: processing time runs to the broker's acknowledgement of the creation: a create held 1 s
     * in the outbox records at least 1 s. A client order is never released and records none.
     */
    @Test
    void processingTimeRunsToPublication() throws Exception {
        awaitPublished();
        Totals before = totals(PROCESSING, null);
        relay.stop();
        try {
            assertEquals(201, create("CL-SLA-MKT-" + UUID.randomUUID(), null).getStatus());
            TimeUnit.SECONDS.sleep(1);
        } finally {
            relay.start();
            relay.nudge();
        }
        awaitUntil(() -> totals(PROCESSING, null).count() == before.count() + 1, "processing time recorded");
        double millis = totals(PROCESSING, null).totalMillis() - before.totalMillis();
        assertTrue(millis >= 1000, "processing time includes the 1 s in the outbox: " + millis + " ms");

        awaitPublished();
        Totals beforeClient = totals(PROCESSING, null);
        long dwellBefore = totals(DWELL, null).count();
        assertEquals(201, create("CL-SLA-CLI-" + UUID.randomUUID(), "CLI").getStatus());
        // The relay records dwell and processing time in one after-commit step: once the client
        // order's dwell is recorded, its processing time would have been too.
        awaitUntil(() -> totals(DWELL, null).count() > dwellBefore, "the client order's publication recorded");
        assertEquals(beforeClient.count(), totals(PROCESSING, null).count(), "a client order records no processing time");
    }

    /** AC-4: every row published records its dwell under its topic, from created_at to the broker's ack. */
    @Test
    void dwellCoversTheTimeInTheOutbox() throws Exception {
        String live = createLiveOrder();
        awaitPublished();
        Map<String, Totals> before = new java.util.HashMap<>();
        relay.stop();
        Map<String, Long> staged;
        try {
            assertEquals(201, create("CL-SLA-DWELL-" + UUID.randomUUID(), null).getStatus());
            assertEquals(201, postFill(live + "-E1", live, "10", null));
            staged = outboxRepository.findAll().stream()
                    .filter(row -> row.getParkedAt() == null)
                    .collect(Collectors.groupingBy(OutboxMessage::getTopic, Collectors.counting()));
            assertTrue(staged.size() >= 2, "rows on the orders and executions topics: " + staged);
            staged.keySet().forEach(topic -> before.put(topic, totals(DWELL, topic)));
            TimeUnit.SECONDS.sleep(1);
        } finally {
            relay.start();
            relay.nudge();
        }
        awaitUntil(() -> staged.entrySet().stream().allMatch(
                        e -> totals(DWELL, e.getKey()).count() - before.get(e.getKey()).count() >= e.getValue()),
                "every staged row's dwell recorded");

        staged.forEach((topic, rows) -> {
            Totals after = totals(DWELL, topic);
            assertEquals(rows.longValue(), after.count() - before.get(topic).count(), "one dwell per row on " + topic);
            double millis = after.totalMillis() - before.get(topic).totalMillis();
            assertTrue(millis >= 1000.0 * rows, topic + ": each row waited at least 1 s, total " + millis + " ms");
        });
    }

    // --- helpers -------------------------------------------------------------------------------

    /** Count and total of every timer of a name, of one {@code topic} when given. */
    private record Totals(long count, double totalMillis) {
    }

    private Totals totals(String name, String topic) {
        var search = meterRegistry.find(name);
        if (topic != null) {
            search = search.tag("topic", topic);
        }
        long count = 0;
        double total = 0;
        for (Timer timer : search.timers()) {
            count += timer.count();
            total += timer.totalTime(TimeUnit.MILLISECONDS);
        }
        return new Totals(count, total);
    }

    private void awaitPublished() throws InterruptedException {
        awaitUntil(() -> outboxRepository.findAll().stream().allMatch(row -> row.getParkedAt() != null),
                "the outbox drained");
    }

    /** A LIMIT create over REST, through the dispatcher; {@code leg} null means a market order (MKT). */
    private MockHttpServletResponse create(String clOrdId, String leg) throws Exception {
        String json = "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"CMD-SLA-" + UUID.randomUUID()
                + "\",\"order\":{\"sessionId\":\"SES-SLA\",\"clOrdId\":\"" + clOrdId + "\",\"account\":\"ACC-PRJ\","
                + "\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"price\":170,\"orderQty\":10,"
                + (leg != null ? "\"leg\":\"" + leg + "\"," : "")
                + "\"timeInForce\":\"DAY\"}}";
        return mockMvc().perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(json))
                .andReturn().getResponse();
    }
}
