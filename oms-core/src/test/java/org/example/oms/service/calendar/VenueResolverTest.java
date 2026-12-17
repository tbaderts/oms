package org.example.oms.service.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0104 AC-3: an order's venue is its exDestination, else its securityExchange, else the default. */
class VenueResolverTest {

    static TradingCalendars xnasAndXswx() {
        TradingCalendarProperties.Venue xnas = new TradingCalendarProperties.Venue(
                "America/New_York", "17:00", null, List.of("2026-12-25"), null, null);
        TradingCalendarProperties.Venue xswx = new TradingCalendarProperties.Venue(
                "Europe/Zurich", "17:30", null, null, null, null);
        return TradingCalendars.from(new TradingCalendarProperties("XNAS", Map.of("XNAS", xnas, "XSWX", xswx)), "17:00", "UTC");
    }

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final VenueResolver resolver = new VenueResolver(xnasAndXswx(), registry);
    private final Logger logger = (Logger) LoggerFactory.getLogger(VenueResolver.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void attach() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(logs);
    }

    /**
     * SPEC-0139 AC-5: the SLA metrics' venue tag is bounded: a configured venue's MIC, OTHER for any
     * other named venue (MIC-shaped or not), the default venue when none is named. Nothing is logged
     * or counted.
     */
    @Test
    void metricTagIsAConfiguredVenueOtherOrTheDefault() {
        assertEquals("XSWX", resolver.metricTag("XSWX", "XNAS"));
        assertEquals("XSWX", resolver.metricTag(" xswx ", null), "trimmed, any case");
        assertEquals("XSWX", resolver.metricTag(null, "XSWX"), "securityExchange next");
        assertEquals("OTHER", resolver.metricTag("my-broker-123", null), "free text");
        assertEquals("OTHER", resolver.metricTag("XLON", null), "a MIC without a calendar");
        assertEquals("XNAS", resolver.metricTag(null, null), "none named: the default venue");
        assertEquals("XNAS", resolver.metricTag(" ", ""), "blank names none");
        assertNull(registry.find(VenueResolver.UNKNOWN_VENUE).counter(), "nothing counted");
        assertThat(logs.list).isEmpty();
    }

    @Test
    void resolvesExDestinationThenSecurityExchangeThenDefault() {
        assertEquals("XSWX", resolver.resolve("O1", "XSWX", "XNAS").mic(), "exDestination first");
        assertEquals("XSWX", resolver.resolve("O2", null, "XSWX").mic(), "securityExchange next");
        assertEquals("XNAS", resolver.resolve("O3", null, null).mic(), "default");
        assertEquals("XNAS", resolver.resolve("O4", "  ", "").mic(), "blank strings name no venue");
        assertEquals("XSWX", resolver.resolve("O5", " xswx ", null).mic(), "trimmed, any case");
        assertEquals("XSWX", resolver.resolve("O6", "", "XSWX").mic(), "a blank exDestination defers to securityExchange");
        assertEquals(ZoneId.of("Europe/Zurich"), resolver.resolve("O1", "XSWX", null).zone());
        assertEquals(LocalTime.of(17, 30), resolver.resolve("O1", "XSWX", null).endOfDay());
        assertEquals(java.util.Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), resolver.resolve("O1", "XSWX", null).nonTradingDays());
        assertNull(registry.find(VenueResolver.UNKNOWN_VENUE).counter(), "no unknown venue counted");
        assertThat(logs.list).noneMatch(e -> e.getLevel() == Level.WARN);
    }

    @Test
    void unknownVenueFallsBackWithWarnAndCounter() {
        assertEquals("XNAS", resolver.resolve("ORD-1", "XLON", null).mic());

        assertEquals(1.0, registry.get(VenueResolver.UNKNOWN_VENUE).tag("venue", "XLON").counter().count());
        assertThat(logs.list).anySatisfy(e -> {
            assertEquals(Level.WARN, e.getLevel());
            assertThat(e.getFormattedMessage()).contains("ORD-1").contains("XLON").contains("XNAS");
        });

        resolver.resolve("ORD-2", "not a mic!", null);
        assertEquals(1.0, registry.get(VenueResolver.UNKNOWN_VENUE).tag("venue", VenueResolver.OTHER).counter().count(),
                "client input that is not a MIC is tagged OTHER");
    }

    @Test
    void venueOfHasNoSideEffects() {
        assertEquals("XSWX", resolver.venueOf("xswx", null));
        assertEquals("XNAS", resolver.venueOf(null, "XLON"));
        assertEquals("XNAS", resolver.venueOf(null, null));
        assertNull(registry.find(VenueResolver.UNKNOWN_VENUE).counter());
        assertThat(logs.list).isEmpty();
    }
}
