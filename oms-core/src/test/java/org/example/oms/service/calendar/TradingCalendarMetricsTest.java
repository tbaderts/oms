package org.example.oms.service.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0104 AC-8: a gauge per venue says how many days of holiday data remain. */
class TradingCalendarMetricsTest {

    @Test
    void coverageGaugeReportsDaysRemaining() {
        var xnas = new TradingCalendarProperties.Venue("America/New_York", "17:00", null, null, null, "2027-12-31");
        var xswx = new TradingCalendarProperties.Venue("Europe/Zurich", "17:30", null, null, null, null);
        TradingCalendars calendars = TradingCalendars.from(
                new TradingCalendarProperties("XNAS", Map.of("XNAS", xnas, "XSWX", xswx)), "17:00", "UTC");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Clock clock = Clock.fixed(Instant.parse("2027-12-01T15:00:00Z"), ZoneOffset.UTC);

        new TradingCalendarMetrics(calendars, registry, clock).registerGauges();

        assertEquals(30.0, registry.get(TradingCalendarMetrics.COVERAGE_DAYS).tag("venue", "XNAS").gauge().value());
        assertNull(registry.find(TradingCalendarMetrics.COVERAGE_DAYS).tag("venue", "XSWX").gauge(),
                "no coverage stated: no gauge");
    }

    @Test
    void venueZoneDecidesTheDate() {
        var xnas = new TradingCalendarProperties.Venue("America/New_York", "17:00", null, null, null, "2027-12-31");
        TradingCalendars calendars = TradingCalendars.from(new TradingCalendarProperties("XNAS", Map.of("XNAS", xnas)), "17:00", "UTC");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Clock clock = Clock.fixed(Instant.parse("2027-12-01T03:00:00Z"), ZoneOffset.UTC); // 2027-11-30 in New York

        new TradingCalendarMetrics(calendars, registry, clock).registerGauges();

        assertEquals(31.0, registry.get(TradingCalendarMetrics.COVERAGE_DAYS).tag("venue", "XNAS").gauge().value());
    }
}
