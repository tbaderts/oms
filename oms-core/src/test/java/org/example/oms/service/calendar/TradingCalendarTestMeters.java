package org.example.oms.service.calendar;

import java.time.Clock;
import java.util.Map;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * Registers the trading-calendar meters a booted test context lacks (SPEC-0100): the coverage gauge
 * exists only for a venue that states {@code holidays-covered-until}, which the test calendar does
 * not, and the unknown-venue counter only after an order names a venue without a calendar. For
 * {@code KnownMeters}, which checks dashboard and alert-rule queries against registered meters.
 */
public final class TradingCalendarTestMeters {

    private TradingCalendarTestMeters() {
    }

    public static void bindTo(MeterRegistry registry) {
        var covered = new TradingCalendarProperties.Venue("UTC", "17:00", null, null, null, "2099-12-31");
        TradingCalendars calendars = TradingCalendars.from(
                new TradingCalendarProperties("XTST", Map.of("XTST", covered)), "17:00", "UTC");
        new TradingCalendarMetrics(calendars, registry, Clock.systemUTC()).registerGauges();
        new VenueResolver(calendars, registry).resolve("known-meters", "ZZZZ", null);
    }
}
