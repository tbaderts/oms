package org.omslab.core.service.eventlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.core.model.OrderEventSchemaVersion;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** SPEC-0111 AC-4, AC-6, AC-7: the production snapshot codec. */
class OrderSnapshotCodecTest {

    private final OrderSnapshotCodec codec = new OrderSnapshotCodec();

    /** AC-7: the constructor Spring calls at context start builds the production chain. */
    @Test
    void productionChainIsComplete() {
        assertEquals(OrderEventSchemaVersion.CURRENT, codec.currentVersion());
    }

    /** AC-6: a newer row is refused before its JSON is even parsed, naming both versions and the row. */
    @Test
    void refusesANewerRowBeforeParsing() {
        int newer = codec.currentVersion() + 1;

        UnsupportedEventSchemaVersionException e = assertThrows(UnsupportedEventSchemaVersionException.class,
                () -> codec.decode("{ this is not json", newer, 4, "ORD-1"));

        assertEquals(newer, e.storedVersion());
        assertEquals(codec.currentVersion(), e.currentVersion());
        assertTrue(e.getMessage().contains("order ORD-1 version 4"), e.getMessage());
        assertTrue(e.getMessage().contains("schema version " + newer), e.getMessage());
        assertTrue(e.getMessage().contains("CURRENT " + codec.currentVersion()), e.getMessage());
    }

    @Test
    void decodesACurrentRowAsStored() {
        Order order = codec.decode("{\"orderId\":\"O-1\",\"version\":17,\"cumQty\":1.50,\"state\":\"LIVE\"}",
                codec.currentVersion(), 3, "O-1");

        assertEquals(17, order.getVersion(), "a current row is not upcast");
        assertEquals(new BigDecimal("1.50"), order.getCumQty());
        assertEquals(State.LIVE, order.getState());
    }

    @Test
    void upcastsAnOlderRow() {
        OrderSnapshotCodec codec = withAStep();
        String stored = "{\"orderId\":\"O-1\",\"version\":17,\"cumQty\":1.50,\"price\":172.0600}";

        Order legacy = codec.decode(stored, null, 3, "O-1");
        Order v1 = codec.decode(stored, 1, 3, "O-1");

        assertEquals(3, legacy.getVersion());
        assertEquals(3, v1.getVersion());
        assertEquals(new BigDecimal("1.50"), legacy.getCumQty(), "the upcast tree keeps the decimal's scale");
        assertEquals(new BigDecimal("172.0600"), legacy.getPrice());
    }

    @Test
    void upcastDoesNotChangeItsArgument() {
        OrderSnapshotCodec codec = withAStep();
        JsonNode stored = JsonMapper.builder().build().readTree("{\"orderId\":\"O-1\",\"version\":17}");

        assertEquals(3, codec.upcast(stored, null, 3).get("version").asLong());
        assertEquals(17, stored.get("version").asLong());
    }

    /** A codec with one step, 1 → 2: the snapshot takes its row's version. Production has none (SPEC-0190). */
    private static OrderSnapshotCodec withAStep() {
        SnapshotUpcastStep step = new SnapshotUpcastStep() {
            @Override
            public int fromVersion() {
                return 1;
            }

            @Override
            public ObjectNode apply(ObjectNode snapshot, long version) {
                return snapshot.put("version", version);
            }
        };
        return OrderSnapshotCodec.withChain(new SnapshotUpcastChain(List.of(step), 2));
    }

    @Test
    void aMissingSnapshotDecodesToNull() {
        assertNull(codec.decode(null, null, 1, "O-1"));
        assertNull(codec.decode("null", null, 1, "O-1"));
    }

    @Test
    void encodeAndDecodeRoundTrip() {
        Order order = Order.builder()
                .orderId("O-1")
                .version(5)
                .orderQty(new BigDecimal("100.0000"))
                .price(new BigDecimal("172.0600"))
                .state(State.FILLED)
                .transactTime(Instant.parse("2025-06-21T10:15:31.123456Z"))
                .build();

        Order read = codec.decode(codec.encode(order), codec.currentVersion(), 5, "O-1");

        assertEquals("O-1", read.getOrderId());
        assertEquals(5, read.getVersion());
        assertEquals(new BigDecimal("100.0000"), read.getOrderQty());
        assertEquals(new BigDecimal("172.0600"), read.getPrice());
        assertEquals(State.FILLED, read.getState());
        assertEquals(order.getTransactTime(), read.getTransactTime());
    }
}
