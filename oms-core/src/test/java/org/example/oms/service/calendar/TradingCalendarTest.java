package org.example.oms.service.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** SPEC-0104 AC-1, AC-2, AC-8: session ends from a venue's calendar. */
class TradingCalendarTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final ZoneId ZURICH = ZoneId.of("Europe/Zurich");
    private static final Set<DayOfWeek> WEEKEND = Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY);

    private static final TradingCalendar XNAS = new TradingCalendar("XNAS", NY, LocalTime.of(17, 0), WEEKEND,
            Set.of(LocalDate.parse("2026-12-25")), Map.of(LocalDate.parse("2026-11-27"), LocalTime.of(14, 0)),
            LocalDate.parse("2027-12-31"));

    private static Instant ny(String localDateTime) {
        return LocalDateTime.parse(localDateTime).atZone(NY).toInstant();
    }

    @Test
    void nextSessionEndSkipsWeekendAndHoliday() {
        assertEquals(ny("2026-12-24T17:00"), XNAS.nextSessionEnd(ny("2026-12-24T10:00")));
        assertEquals(ny("2026-12-28T17:00"), XNAS.nextSessionEnd(ny("2026-12-24T17:30")), "holiday Friday and the weekend skipped");
        assertEquals(ny("2026-12-28T17:00"), XNAS.nextSessionEnd(ny("2026-12-26T09:00")), "Saturday");
        assertEquals(ny("2026-12-24T17:00"), XNAS.nextSessionEnd(ny("2026-12-24T17:00")), "exactly at the end: same day");
        assertFalse(XNAS.isTradingDay(LocalDate.parse("2026-12-25")));
        assertFalse(XNAS.isTradingDay(LocalDate.parse("2026-12-27")));
        assertTrue(XNAS.isTradingDay(LocalDate.parse("2026-12-28")));
        assertTrue(XNAS.sessionEnd(LocalDate.parse("2026-12-25")).isEmpty());
    }

    @Test
    void earlyCloseEndsTheSessionEarly() {
        assertEquals(ny("2026-11-27T14:00"), XNAS.nextSessionEnd(ny("2026-11-27T10:00")));
        assertEquals(ny("2026-11-30T17:00"), XNAS.nextSessionEnd(ny("2026-11-27T15:00")));
        assertEquals(LocalTime.of(14, 0), XNAS.endOfDayOn(LocalDate.parse("2026-11-27")));
        assertEquals(Set.of(LocalTime.of(14, 0), LocalTime.of(17, 0)), XNAS.endOfDayTimes());
    }

    @Test
    void sessionEndsAcrossDaylightSavingSwitches() {
        // US: 2026-03-08 (spring forward, a Sunday) and 2026-11-01 (fall back, a Sunday)
        assertEquals(Instant.parse("2026-03-06T22:00:00Z"), XNAS.nextSessionEnd(ny("2026-03-06T12:00")), "EST");
        assertEquals(Instant.parse("2026-03-09T21:00:00Z"), XNAS.nextSessionEnd(ny("2026-03-07T12:00")), "EDT after the switch");
        assertEquals(Instant.parse("2026-11-02T22:00:00Z"), XNAS.nextSessionEnd(ny("2026-10-31T12:00")), "EST after the switch");
        // Zurich: 2026-03-29 (a Sunday)
        TradingCalendar xswx = new TradingCalendar("XSWX", ZURICH, LocalTime.of(17, 30), WEEKEND, Set.of(), Map.of(), null);
        assertEquals(Instant.parse("2026-03-27T16:30:00Z"), xswx.nextSessionEnd(Instant.parse("2026-03-27T08:00:00Z")), "CET");
        assertEquals(Instant.parse("2026-03-30T15:30:00Z"), xswx.nextSessionEnd(Instant.parse("2026-03-28T08:00:00Z")), "CEST");
    }

    @Test
    void everyDayVenueTradesEveryCalendarDay() {
        TradingCalendar every = TradingCalendar.everyDay("XNAS", LocalTime.of(17, 0), NY);
        assertEquals(ny("2026-12-25T17:00"), every.nextSessionEnd(ny("2026-12-25T10:00")));
        assertEquals(ny("2026-12-27T17:00"), every.nextSessionEnd(ny("2026-12-26T17:30")));
        assertEquals(OptionalLong.empty(), every.coverageDays(LocalDate.parse("2026-12-01")));
    }

    @Test
    void coverageDays() {
        assertEquals(OptionalLong.of(30), XNAS.coverageDays(LocalDate.parse("2027-12-01")));
        assertEquals(OptionalLong.of(0), XNAS.coverageDays(LocalDate.parse("2027-12-31")));
        assertEquals(OptionalLong.of(-1), XNAS.coverageDays(LocalDate.parse("2028-01-01")));
    }
}
