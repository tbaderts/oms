package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.ArrayList;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.oms.mapper.OrderMessageMapper;
import org.example.oms.model.OutboxMessage;
import org.example.oms.projection.ProjectionRebuilder;
import org.example.oms.service.OrderReplayService;
import org.example.oms.service.OutboxPayloads;
import org.example.oms.service.eventlog.OrderSnapshotCodec;
import org.example.oms.service.eventlog.UnsupportedEventSchemaVersionException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0111: every production reader of {@code order_events.order_snapshot} decodes it through the
 * upcasting codec; stored rows are never rewritten; a row of a newer schema version is refused.
 *
 * <p>Runs in a database of its own: projection rebuilds read every order's events, and one test
 * stores a row of a newer schema version for a while.
 */
class SnapshotUpcastIntegrationTest extends AbstractFillFlowIntegrationTest {

    static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    /** A plain mapper: the stored JSON decoded with no upcasting. */
    static final JsonMapper PLAIN = JsonMapper.builder().build();

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("snapshot_upcast", "commands-snapshot-upcast");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-snapshot-upcast");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired OrderSnapshotCodec codec;
    @Autowired OrderReplayService replayService;
    @Autowired ProjectionRebuilder projectionRebuilder;
    @Autowired OutboxPayloads outboxPayloads;
    @Autowired OrderMessageMapper orderMessageMapper;

    /**
     * Design risk "encoding": decoding a stored snapshot and encoding it again keeps every field and
     * value, up to the text form of instants and decimals. Plan task T-4 ran this while Hibernate still
     * wrote the snapshots, which showed the codec writes what Hibernate wrote; since the appender
     * encodes through the codec it is a round-trip guard. Hibernate's own format (instants as
     * epoch-second decimals) is decoded in the golden fixture {@code legacy-hibernate-epoch-instants-event.json}.
     */
    @Test
    void storedSnapshotsRoundTripThroughTheCodec() throws Exception {
        String orderId = filledOrder();

        List<String> stored = jdbc.queryForList(
                "select order_snapshot::text from order_events where order_id = ? order by version", String.class, orderId);
        assertTrue(stored.size() >= 3, "create, accept and fill: " + stored.size());
        JsonNode last = JSON.readTree(stored.get(stored.size() - 1));
        assertTrue(last.hasNonNull("transactTime") && last.hasNonNull("avgPx"), "instants and decimals present: " + last);

        for (String text : stored) {
            JsonNode written = JSON.readTree(text);
            var order = codec.decode(text, codec.currentVersion(), written.get("txNr").asLong(), orderId);
            JsonNode encoded = JSON.readTree(codec.encode(order));
            List<String> diff = new ArrayList<>();
            sameValues("", written, encoded, diff);
            assertTrue(diff.isEmpty(), "the codec encodes differently from what was stored: " + diff);
        }
    }

    /**
     * AC-1: an entry stored as a legacy row (no schema_version) with a pre-SPEC-0027 txNr reads, over
     * the query API, with its txNr equal to its version and every other value as stored.
     */
    @Test
    void eventHistoryCorrectsALegacyTxNr() throws Exception {
        String orderId = filledOrder();
        JsonNode before = entry(events(orderId), 2);
        assertEquals(2, before.get("orderSnapshot").get("txNr").asLong(), "a current row reads as stored");

        makeLegacy(orderId, 2);
        JsonNode stored = JSON.readTree(storedSnapshot(orderId, 2));
        assertEquals(STALE_TX_NR, stored.get("txNr").asLong(), "the row stores the old counter");

        JsonNode after = entry(events(orderId), 2);
        JsonNode snapshot = after.get("orderSnapshot");
        assertEquals(after.get("version").asLong(), snapshot.get("txNr").asLong(), "txNr is the entry's version");
        assertEquals(before, after, "the legacy entry reads exactly as the current one did");
        List<String> diff = new ArrayList<>();
        for (String field : stored.propertyNames()) {
            if (!field.equals("txNr") && snapshot.has(field) && !emptyListForNull(stored.get(field), snapshot.get(field))) {
                sameValues("orderSnapshot." + field, stored.get(field), snapshot.get(field), diff);
            }
        }
        assertTrue(diff.isEmpty(), "every other snapshot value is the stored one: " + diff);
        assertTrue(snapshot.has("orderId") && snapshot.has("cumQty") && snapshot.has("state"), "a full snapshot: " + snapshot);
    }

    /**
     * AC-2: with every event of the order a legacy row (its latest one included), replay gives the
     * latest version as txNr, and a projection rebuild reproduces the rows it built from the same
     * history stored as version 2.
     */
    @Test
    void replayAndRebuildReadALegacyRowAsItsVersion() throws Exception {
        String orderId = createLiveOrder(null, "ACC-UPCAST");
        assertEquals(201, postFill("EX-" + UUID.randomUUID(), orderId, "40", "2025-06-21T10:15:31.123Z", "170.25"));
        assertEquals(201, postFill("EX-" + UUID.randomUUID(), orderId, "60", "2025-06-21T10:15:32.456Z", "170.5"));
        awaitUntil(() -> state(orderId) == State.FILLED, orderId + " FILLED");
        awaitPublished(orderId);
        long latest = latestVersion(orderId);

        projectionRebuilder.rebuild("order_execution");
        List<Map<String, Object>> fromCurrent = projectionRows(orderId);
        assertEquals(2, fromCurrent.size(), "one projection row per fill");

        for (long v = 1; v <= latest; v++) {
            makeLegacy(orderId, v);
        }

        assertEquals(latest, replayService.replay(orderId).orElseThrow().getTxNr(), "replay reads the event version");
        projectionRebuilder.rebuild("order_execution");
        assertEquals(fromCurrent, projectionRows(orderId), "the rebuild from legacy rows equals the one from v2 rows");
    }

    /**
     * AC-4: a new order's events are all stamped version 2 and every reader returns their snapshot
     * exactly as stored.
     */
    @Test
    void newEventsAreStampedVersionTwoAndReadAsStored() throws Exception {
        String orderId = filledOrder();
        awaitPublished(orderId);
        List<Integer> versions = jdbc.queryForList(
                "select schema_version from order_events where order_id = ? order by version", Integer.class, orderId);
        assertTrue(versions.size() >= 3, "create, accept and fill: " + versions);
        assertTrue(versions.stream().allMatch(v -> v != null && v == 2), "every row is stamped version 2: " + versions);

        JsonNode history = events(orderId);
        for (long v = 1; v <= versions.size(); v++) {
            String text = storedSnapshot(orderId, v);
            Order asStored = PLAIN.readValue(text, Order.class);

            List<String> diff = new ArrayList<>();
            JsonNode stored = JSON.readTree(text);
            JsonNode snapshot = entry(history, v).get("orderSnapshot");
            for (String field : stored.propertyNames()) {
                if (snapshot.has(field) && !emptyListForNull(stored.get(field), snapshot.get(field))) {
                    sameValues("v" + v + ".orderSnapshot." + field, stored.get(field), snapshot.get(field), diff);
                }
            }
            sameValues("v" + v + ".replayAt", stored, JSON.valueToTree(replayService.replayAt(orderId, v).orElseThrow()), diff);
            assertTrue(diff.isEmpty(), "read as stored: " + diff);

            OutboxMessage pointer = OutboxMessage.builder()
                    .aggregateType(OutboxMessage.AggregateType.ORDER)
                    .aggregateId(orderId)
                    .orderId(orderId)
                    .topic("orders")
                    .aggregateVersion(v)
                    .createdAt(Instant.now())
                    .attempts(0)
                    .build();
            var resolution = outboxPayloads.resolve(List.of(pointer)).get(pointer);
            assertNull(resolution.failure(), "the pointer to v" + v + " resolves");
            assertEquals(orderMessageMapper.toOrderMessage(asStored, v), resolution.record(),
                    "the pointer to v" + v + " publishes the stored snapshot");
        }

        // The projection rebuild reads the fill's v2 snapshot as stored too.
        projectionRebuilder.rebuild("order_execution");
        List<Map<String, Object>> rows = projectionRows(orderId);
        assertEquals(1, rows.size(), "one fill, one projection row");
        Map<String, Object> row = rows.get(0);
        JsonNode fillSnapshot = JSON.readTree(storedSnapshot(orderId, ((Number) row.get("order_version")).longValue()));
        assertEquals(fillSnapshot.get("clOrdId").asString(), row.get("cl_ord_id"));
        assertEquals(fillSnapshot.get("account").asString(), row.get("account"));
        assertEquals(fillSnapshot.get("state").asString(), row.get("state"));
        assertEquals(0, fillSnapshot.get("orderQty").decimalValue().compareTo((java.math.BigDecimal) row.get("order_qty")));
        assertEquals(0, fillSnapshot.get("cumQty").decimalValue().compareTo((java.math.BigDecimal) row.get("cum_qty")));
        assertEquals(0, fillSnapshot.get("avgPx").decimalValue().compareTo((java.math.BigDecimal) row.get("avg_px")));
    }

    /**
     * AC-5: reads that upcast never write: the legacy rows' stored snapshot text and schema version
     * are byte-for-byte the same after the events endpoint, replay, replayAt and a projection rebuild.
     */
    @Test
    void upcastingReadsLeaveStoredRowsUnchanged() throws Exception {
        String orderId = filledOrder();
        awaitPublished(orderId);
        long latest = latestVersion(orderId);
        for (long v = 1; v <= latest; v++) {
            makeLegacy(orderId, v);
        }
        List<Map<String, Object>> before = storedRows(orderId);

        events(orderId);
        replayService.replay(orderId).orElseThrow();
        for (long v = 1; v <= latest; v++) {
            replayService.replayAt(orderId, v).orElseThrow();
        }
        projectionRebuilder.rebuild("order_execution");

        assertEquals(before, storedRows(orderId), "the stored rows are unchanged");
        assertTrue(before.stream().allMatch(row -> row.get("schema_version") == null), "still legacy rows: " + before);
    }

    /**
     * AC-6: a row of a newer schema version than this build reads is refused by every reader: the
     * query API answers a 500 problem naming both versions, replay throws, and a rebuild fails and
     * leaves the projection as it was.
     */
    @Test
    void aNewerRowIsRefusedByEveryReader() throws Exception {
        String orderId = filledOrder();
        awaitPublished(orderId);
        projectionRebuilder.rebuild("order_execution");
        List<Map<String, Object>> projected = projectionRows(orderId);
        long latest = latestVersion(orderId);
        int newer = codec.currentVersion() + 1;

        jdbc.update("update order_events set schema_version = ? where order_id = ? and version = ?", newer, orderId, latest);
        try {
            MvcResult response = mockMvc().perform(get("/api/query/orders/{orderId}/events", orderId)).andReturn();
            assertEquals(500, response.getResponse().getStatus());
            assertTrue(response.getResponse().getContentType().startsWith("application/problem+json"),
                    response.getResponse().getContentType());
            JsonNode problem = JSON.readTree(response.getResponse().getContentAsString());
            assertEquals("urn:oms:error:unsupported-event-schema-version", problem.get("type").asString());
            String detail = problem.get("detail").asString();
            assertTrue(detail.contains("schema version " + newer) && detail.contains("CURRENT " + codec.currentVersion()),
                    "the detail names both versions: " + detail);
            assertEquals(newer, problem.get("storedVersion").asInt());
            assertEquals(codec.currentVersion(), problem.get("currentVersion").asInt());
            assertFalse(problem.toString().contains("orderSnapshot"), "no snapshot is returned: " + problem);

            UnsupportedEventSchemaVersionException replay = assertThrows(UnsupportedEventSchemaVersionException.class,
                    () -> replayService.replay(orderId));
            assertEquals(newer, replay.storedVersion());
            assertEquals(codec.currentVersion(), replay.currentVersion());
            assertTrue(replay.getMessage().contains(orderId), replay.getMessage());

            assertThrows(UnsupportedEventSchemaVersionException.class, () -> projectionRebuilder.rebuild("order_execution"));
            assertEquals(projected, projectionRows(orderId), "the failed rebuild changed nothing");
        } finally {
            jdbc.update("update order_events set schema_version = ? where order_id = ? and version = ?",
                    codec.currentVersion(), orderId, latest);
        }
    }

    // ---------------------------------------------------------------------------------------------

    static final long STALE_TX_NR = 17;

    /** Makes a stored row legacy: no schema_version, and a pre-SPEC-0027 counter as its snapshot's txNr. */
    void makeLegacy(String orderId, long version) {
        assertEquals(1, jdbc.update("update order_events set schema_version = null, "
                + "order_snapshot = jsonb_set(order_snapshot, '{txNr}', '" + STALE_TX_NR + "') "
                + "where order_id = ? and version = ?", orderId, version));
    }

    String storedSnapshot(String orderId, long version) {
        return jdbc.queryForObject("select order_snapshot::text from order_events where order_id = ? and version = ?",
                String.class, orderId, version);
    }

    List<Map<String, Object>> storedRows(String orderId) {
        return jdbc.queryForList("select version, order_snapshot::text as snapshot, schema_version from order_events "
                + "where order_id = ? order by version", orderId);
    }

    long latestVersion(String orderId) {
        return jdbc.queryForObject("select max(version) from order_events where order_id = ?", Long.class, orderId);
    }

    List<Map<String, Object>> projectionRows(String orderId) {
        return jdbc.queryForList("select * from order_execution_projection where order_id = ? order by id", orderId);
    }

    /** Waits until the relay has published every outbox row of the order, so no pointer reads it later. */
    void awaitPublished(String orderId) throws InterruptedException {
        awaitUntil(() -> jdbc.queryForObject("select count(*) from outbox where aggregate_id = ?", Long.class, orderId) == 0,
                orderId + " published");
    }

    /** The order's history from the query API. */
    JsonNode events(String orderId) throws Exception {
        MvcResult response = mockMvc().perform(get("/api/query/orders/{orderId}/events", orderId)).andReturn();
        assertEquals(200, response.getResponse().getStatus(), response.getResponse().getContentAsString());
        return JSON.readTree(response.getResponse().getContentAsString());
    }

    /** The query DTO lists a stored null list (e.g. {@code notices}) as an empty one, by contract. */
    static boolean emptyListForNull(JsonNode stored, JsonNode dto) {
        return (stored == null || stored.isNull()) && dto != null && dto.isArray() && dto.isEmpty();
    }

    static JsonNode entry(JsonNode history, long version) {
        for (JsonNode entry : history) {
            if (entry.get("version").asLong() == version) {
                return entry;
            }
        }
        throw new AssertionError("no entry of version " + version + " in " + history);
    }

    /** A LIMIT order for 100, filled in one go over REST at a fixed transactTime. */
    String filledOrder() throws Exception {
        String orderId = createLiveOrder(null, "ACC-UPCAST");
        assertEquals(201, postFill("EX-" + UUID.randomUUID(), orderId, "100", "2025-06-21T10:15:31.123Z", "170.25"));
        awaitUntil(() -> state(orderId) == State.FILLED, orderId + " FILLED");
        return orderId;
    }

    /**
     * Every field of either tree that differs in the other, by path: a null equals a missing field,
     * numbers compare as decimals and strings that are both instants compare as instants.
     */
    static void sameValues(String path, JsonNode a, JsonNode b, List<String> diff) {
        boolean aNull = a == null || a.isNull() || a.isMissingNode();
        boolean bNull = b == null || b.isNull() || b.isMissingNode();
        if (aNull || bNull) {
            if (aNull != bNull) {
                diff.add(path + " (" + a + " vs " + b + ")");
            }
            return;
        }
        if (a.isObject() && b.isObject()) {
            java.util.Set<String> names = new java.util.TreeSet<>(a.propertyNames());
            names.addAll(b.propertyNames());
            for (String name : names) {
                sameValues(path + "." + name, a.get(name), b.get(name), diff);
            }
        } else if (a.isArray() && b.isArray()) {
            if (a.size() != b.size()) {
                diff.add(path + " (" + a + " vs " + b + ")");
                return;
            }
            for (int i = 0; i < a.size(); i++) {
                sameValues(path + "[" + i + "]", a.get(i), b.get(i), diff);
            }
        } else if (a.isNumber() && b.isNumber()) {
            if (a.decimalValue().compareTo(b.decimalValue()) != 0) {
                diff.add(path + " (" + a + " vs " + b + ")");
            }
        } else if (!a.equals(b) && !sameInstant(a, b)) {
            diff.add(path + " (" + a + " vs " + b + ")");
        }
    }

    static boolean sameInstant(JsonNode a, JsonNode b) {
        try {
            return java.time.Instant.parse(instantText(a)).equals(java.time.Instant.parse(instantText(b)));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** An instant as ISO text, from ISO text or from epoch seconds with a fraction. */
    private static String instantText(JsonNode node) {
        if (node.isNumber()) {
            java.math.BigDecimal seconds = node.decimalValue();
            long whole = seconds.longValue();
            int nanos = seconds.subtract(java.math.BigDecimal.valueOf(whole)).movePointRight(9).intValue();
            return java.time.Instant.ofEpochSecond(whole, nanos).toString();
        }
        return node.asString();
    }
}
