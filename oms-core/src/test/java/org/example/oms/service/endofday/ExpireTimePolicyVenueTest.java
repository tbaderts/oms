package org.example.oms.service.endofday;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.example.common.model.TimeInForce;
import org.example.oms.service.calendar.TradingCalendarProperties;
import org.example.oms.service.calendar.TradingCalendars;
import org.example.oms.service.calendar.VenueResolver;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0104 AC-1, AC-3, AC-6: the expire time comes from the order's venue calendar; GTD ignores it. */
class ExpireTimePolicyVenueTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final ZoneId ZURICH = ZoneId.of("Europe/Zurich");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ExpireTimePolicy policy;

    ExpireTimePolicyVenueTest() {
        TradingCalendarProperties.Venue xnas = new TradingCalendarProperties.Venue(
                "America/New_York", "17:00", null, List.of("2026-12-25"), null, null);
        TradingCalendarProperties.Venue xswx = new TradingCalendarProperties.Venue(
                "Europe/Zurich", "17:30", null, null, null, null);
        TradingCalendars calendars = TradingCalendars.from(
                new TradingCalendarProperties("XNAS", Map.of("XNAS", xnas, "XSWX", xswx)), "17:00", "UTC");
        policy = new ExpireTimePolicy(calendars, new VenueResolver(calendars, registry));
    }

    private static Instant at(String localDateTime, ZoneId zone) {
        return LocalDateTime.parse(localDateTime).atZone(zone).toInstant();
    }

    @Test
    void goodTillDateIgnoresTheCalendar() {
        Instant onHoliday = at("2026-12-25T12:00", NY);
        assertEquals(onHoliday, policy.expireTimeFor(TimeInForce.GOOD_TILL_DATE, onHoliday, at("2026-12-24T10:00", NY),
                "GTD", "XNAS", null));
        assertThrows(IllegalArgumentException.class, () -> policy.expireTimeFor(TimeInForce.GOOD_TILL_CANCEL, null,
                at("2026-12-24T10:00", NY), "GTC", "XNAS", null));
    }

    @Test
    void sessionBoundOrdersUseTheResolvedVenue() {
        Instant received = at("2026-12-24T17:30", NY); // 23:30 Zurich, after both cutoffs
        assertEquals(at("2026-12-28T17:00", NY), policy.expireTimeFor(TimeInForce.DAY, null, received, "D", "XNAS", null),
                "holiday and weekend skipped");
        assertEquals(at("2026-12-25T17:30", ZURICH), policy.expireTimeFor(TimeInForce.DAY, null, received, "D", "XSWX", null),
                "XSWX has no holiday on 12-25");
        assertEquals(at("2026-12-25T17:30", ZURICH),
                policy.expireTimeFor(TimeInForce.IMMEDIATE_OR_CANCEL, null, received, "I", null, "XSWX"));
        assertEquals(at("2026-12-28T17:00", NY), policy.expireTimeFor(null, null, received, "N", null, null),
                "no time in force is DAY on the default venue");
        assertEquals(at("2026-12-28T17:00", NY), policy.expireTimeFor(TimeInForce.DAY, null, received, "U", "XLON", null),
                "unknown venue: default");
        assertEquals(1.0, registry.get("oms.trading-calendar.unknown-venue").tag("venue", "XLON").counter().count());
    }

    @Test
    void methodsWithoutAVenueMeanTheDefaultVenue() {
        Instant received = at("2026-12-24T17:30", NY);
        assertEquals(at("2026-12-28T17:00", NY), policy.expireTimeFor(TimeInForce.DAY, null, received));
        assertEquals(at("2026-12-28T17:00", NY), policy.nextCutoff(received));
        assertEquals(at("2026-12-25T17:00", NY), policy.cutoffOn(java.time.LocalDate.parse("2026-12-25")));
    }
}
