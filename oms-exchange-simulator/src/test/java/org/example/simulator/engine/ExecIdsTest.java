package org.example.simulator.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import io.github.jaspeen.ulid.ULID;

/** SPEC-0087 AC-5, design D3: a fill's execId is a ULID, the same every time for the same fill. */
class ExecIdsTest {

    static final Pattern ULID_PATTERN = Pattern.compile("^[0-9A-HJKMNP-TV-Z]{26}$");

    private static final Instant ORDER_TIME = Instant.parse("2026-12-02T09:30:00.123Z");

    @Test
    void deterministicPerOrderAndFill() {
        String orderId = "01JF0000000000000000000000";
        String first = ExecIds.of(orderId, ORDER_TIME, 1);

        assertTrue(ULID_PATTERN.matcher(first).matches(), first);
        assertFalse(first.contains(orderId));
        assertEquals(first, ExecIds.of(orderId, ORDER_TIME, 1), "a redelivered order repeats its execIds");
        assertNotEquals(first, ExecIds.of(orderId, ORDER_TIME, 2), "another fill");
        assertNotEquals(first, ExecIds.of("01JF0000000000000000000001", ORDER_TIME, 1), "another order");
        assertEquals(ORDER_TIME.toEpochMilli(), ULID.fromString(first).getTimestamp(), "carries the order's time");

        String legacy = ExecIds.of("ORD-78ccba4e-8c51-4a57-ad3a-6fee10ef6576", ORDER_TIME, 1);
        assertTrue(ULID_PATTERN.matcher(legacy).matches(), legacy);
        assertFalse(legacy.contains("ORD-"));

        String untimed = ExecIds.of(orderId, null, 1);
        assertTrue(ULID_PATTERN.matcher(untimed).matches(), untimed);
        assertEquals(0L, ULID.fromString(untimed).getTimestamp());
    }
}
