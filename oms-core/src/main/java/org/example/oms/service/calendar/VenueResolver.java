package org.example.oms.service.calendar;

import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * The venue of an order (SPEC-0104): its {@code exDestination}, else its {@code securityExchange},
 * else the default venue. A venue without a calendar falls back to the default venue; {@link #resolve}
 * then logs a WARN naming the order and counts it in {@code oms.trading-calendar.unknown-venue{venue}}.
 */
@Component
@Slf4j
public class VenueResolver {

    static final String UNKNOWN_VENUE = "oms.trading-calendar.unknown-venue";
    /** The tag value of a venue that does not look like a MIC: client input must not grow the series. */
    static final String OTHER = "OTHER";
    private static final Pattern MIC = Pattern.compile("[A-Z0-9]{4}");

    private final TradingCalendars calendars;
    private final MeterRegistry meterRegistry;

    public VenueResolver(TradingCalendars calendars, MeterRegistry meterRegistry) {
        this.calendars = calendars;
        this.meterRegistry = meterRegistry;
    }

    /** The calendar of the order's venue; an unknown venue is logged and counted, and gets the default. */
    public TradingCalendar resolve(String orderId, String exDestination, String securityExchange) {
        String venue = named(exDestination, securityExchange);
        if (venue == null) {
            return calendars.defaultVenue();
        }
        return calendars.venue(venue).orElseGet(() -> {
            TradingCalendar fallback = calendars.defaultVenue();
            log.warn("Order {} names venue {}, which has no trading calendar; using default venue {}",
                    orderId, venue, fallback.mic());
            meterRegistry.counter(UNKNOWN_VENUE, "venue", MIC.matcher(venue).matches() ? venue : OTHER).increment();
            return fallback;
        });
    }

    /** The MIC whose calendar applies to the order, as {@link #resolve}, without logging or counting. */
    public String venueOf(String exDestination, String securityExchange) {
        String venue = named(exDestination, securityExchange);
        return (venue == null ? calendars.defaultVenue() : calendars.venue(venue).orElse(calendars.defaultVenue())).mic();
    }

    /**
     * The venue tag of the SLA metrics (SPEC-0139): the MIC of a venue with a calendar, {@value #OTHER}
     * for any other named venue, or the default venue when none is named. Bounded by the configuration,
     * so client input cannot grow the series; nothing is logged or counted.
     */
    public String metricTag(String exDestination, String securityExchange) {
        String venue = named(exDestination, securityExchange);
        if (venue == null) {
            return calendars.defaultVenue().mic();
        }
        return calendars.venue(venue).map(TradingCalendar::mic).orElse(OTHER);
    }

    /** The venue the order names, trimmed and upper case, or null when it names none. */
    private static String named(String exDestination, String securityExchange) {
        if (exDestination != null && !exDestination.isBlank()) {
            return TradingCalendars.normalise(exDestination);
        }
        if (securityExchange != null && !securityExchange.isBlank()) {
            return TradingCalendars.normalise(securityExchange);
        }
        return null;
    }
}
