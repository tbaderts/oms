package org.example.oms.service.calendar;

import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The trading calendars as configured under {@code oms.trading-calendar} (SPEC-0104): raw strings,
 * validated by {@link TradingCalendars#from}, so that an error names the offending property.
 *
 * @param defaultVenue the venue of an order that names none, or names one without a calendar
 *                     (default {@code XNAS})
 * @param venues       the calendars by MIC; none configured means one every-day default venue
 */
@ConfigurationProperties("oms.trading-calendar")
public record TradingCalendarProperties(String defaultVenue, Map<String, Venue> venues) {

    /**
     * One venue's calendar.
     *
     * @param zone                 time zone; the default venue falls back to {@code oms.end-of-day.zone}
     * @param endOfDayTime         {@code H:mm}; the default venue falls back to {@code oms.end-of-day.time}
     * @param nonTradingDays       weekdays without a session; absent means Saturday and Sunday, empty
     *                             means every day trades
     * @param holidays             ISO dates without a session
     * @param earlyCloses          trading dates whose session ends earlier
     * @param holidaysCoveredUntil the last ISO date the holiday data covers (drives the coverage gauge)
     */
    public record Venue(
            String zone,
            String endOfDayTime,
            List<String> nonTradingDays,
            List<String> holidays,
            List<EarlyClose> earlyCloses,
            String holidaysCoveredUntil) {}

    /** An early close: {@code date} (ISO) ends at {@code time} ({@code H:mm}). */
    public record EarlyClose(String date, String time) {}
}
