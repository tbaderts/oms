package org.example.oms.service.calendar;

import java.time.Clock;
import java.time.LocalDate;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;

/**
 * How many days of holiday data each venue's calendar has left (SPEC-0104):
 * {@code oms.trading-calendar.coverage.days{venue}}, from today in the venue's zone to its
 * {@code holidays-covered-until}, for the venues that state one. An alert (SPEC-0100) fires before a
 * calendar runs out. Only where end of day runs, so the query instance does not publish a second copy.
 */
@Component
@ConditionalOnProperty(prefix = "oms.end-of-day", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TradingCalendarMetrics {

    static final String COVERAGE_DAYS = "oms.trading-calendar.coverage.days";

    private final TradingCalendars calendars;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    public TradingCalendarMetrics(TradingCalendars calendars, MeterRegistry meterRegistry, Clock clock) {
        this.calendars = calendars;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
    }

    @PostConstruct
    void registerGauges() {
        for (TradingCalendar venue : calendars.all()) {
            if (venue.holidaysCoveredUntil() != null) {
                Gauge.builder(COVERAGE_DAYS, venue, v -> v.coverageDays(LocalDate.now(clock.withZone(v.zone()))).orElse(0))
                        .description("Days of holiday data left in the venue's trading calendar")
                        .tag("venue", venue.mic())
                        .register(meterRegistry);
            }
        }
    }
}
