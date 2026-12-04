package org.example.oms.service.endofday;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

/**
 * SPEC-0093 AC-3 (F3): end of day runs at the cutoff it was scheduled for, the configured time nearest
 * to when it fires, whether the trigger fires a little early or a little late.
 */
class EndOfDayTimesTest {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    private static Instant ny(String localDateTime) {
        return ZonedDateTime.of(java.time.LocalDateTime.parse(localDateTime), NEW_YORK).toInstant();
    }

    @Test
    void nearestCutoff() {
        LocalTime five = LocalTime.of(17, 0);
        Instant cutoff = ny("2026-12-03T17:00");

        assertEquals(cutoff, EndOfDayTimes.nearestCutoff(cutoff.minusMillis(10), five, NEW_YORK), "fired early");
        assertEquals(cutoff, EndOfDayTimes.nearestCutoff(cutoff.plusMillis(250), five, NEW_YORK), "fired late");
        assertEquals(cutoff, EndOfDayTimes.nearestCutoff(cutoff, five, NEW_YORK), "on time");

        // A cutoff at midnight: firing a moment before it is still that midnight, not the previous one.
        LocalTime midnight = LocalTime.MIDNIGHT;
        Instant dec4 = ny("2026-12-04T00:00");
        assertEquals(dec4, EndOfDayTimes.nearestCutoff(dec4.minusMillis(10), midnight, NEW_YORK));
        assertEquals(dec4, EndOfDayTimes.nearestCutoff(dec4.plusMillis(10), midnight, NEW_YORK));

        // Across the end of daylight saving time (1 Nov 2026 in New York) the local time still holds.
        assertEquals(ny("2026-11-01T17:00"), EndOfDayTimes.nearestCutoff(ny("2026-11-01T16:59:59.990"), five, NEW_YORK));
    }
}
