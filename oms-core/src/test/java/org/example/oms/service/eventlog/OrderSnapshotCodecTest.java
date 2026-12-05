package org.example.oms.service.eventlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;

import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.oms.model.OrderEventSchemaVersion;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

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
        Order order = codec.decode("{\"orderId\":\"O-1\",\"txNr\":17,\"cumQty\":1.50,\"state\":\"LIVE\"}",
                codec.currentVersion(), 3, "O-1");

        assertEquals(17, order.getTxNr(), "a current row is not upcast");
        assertEquals(new BigDecimal("1.50"), order.getCumQty());
        assertEquals(State.LIVE, order.getState());
    }

    @Test
    void upcastsAVersionOneRowToTheEventVersion() {
        String stored = "{\"orderId\":\"O-1\",\"txNr\":17,\"cumQty\":1.50,\"price\":172.0600}";

        Order legacy = codec.decode(stored, null, 3, "O-1");
        Order v1 = codec.decode(stored, 1, 3, "O-1");

        assertEquals(3, legacy.getTxNr());
        assertEquals(3, v1.getTxNr());
        assertEquals(new BigDecimal("1.50"), legacy.getCumQty(), "the upcast tree keeps the decimal's scale");
        assertEquals(new BigDecimal("172.0600"), legacy.getPrice());
    }

    @Test
    void upcastDoesNotChangeItsArgument() {
        JsonNode stored = JsonMapper.builder().build().readTree("{\"orderId\":\"O-1\",\"txNr\":17}");

        assertEquals(3, codec.upcast(stored, null, 3).get("txNr").asLong());
        assertEquals(17, stored.get("txNr").asLong());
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
                .txNr(5)
                .orderQty(new BigDecimal("100.0000"))
                .price(new BigDecimal("172.0600"))
                .state(State.FILLED)
                .transactTime(Instant.parse("2025-06-21T10:15:31.123456Z"))
                .build();

        Order read = codec.decode(codec.encode(order), codec.currentVersion(), 5, "O-1");

        assertEquals("O-1", read.getOrderId());
        assertEquals(5, read.getTxNr());
        assertEquals(new BigDecimal("100.0000"), read.getOrderQty());
        assertEquals(new BigDecimal("172.0600"), read.getPrice());
        assertEquals(State.FILLED, read.getState());
        assertEquals(order.getTransactTime(), read.getTransactTime());
    }
}
