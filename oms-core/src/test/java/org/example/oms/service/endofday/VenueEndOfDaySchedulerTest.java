package org.example.oms.service.endofday;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.example.oms.service.calendar.TradingCalendar;
import org.example.oms.service.calendar.TradingCalendarProperties;
import org.example.oms.service.calendar.TradingCalendars;
import org.example.oms.service.leadership.Leadership;
import org.example.oms.service.leadership.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/** SPEC-0104 AC-5: end of day runs per venue, only on its trading days, at that day's end of day. */
class VenueEndOfDaySchedulerTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final ZoneId ZURICH = ZoneId.of("Europe/Zurich");
    private static final LocalTime FIVE = LocalTime.of(17, 0);
    private static final LocalTime TWO = LocalTime.of(14, 0);

    private final EndOfDayService endOfDayService = mock(EndOfDayService.class);
    private final OrderExpiryService orderExpiryService = mock(OrderExpiryService.class);
    private final Leadership leadership = mock(Leadership.class);
    private final TradingCalendars calendars;
    private final Logger logger = (Logger) LoggerFactory.getLogger(EndOfDayScheduler.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    VenueEndOfDaySchedulerTest() {
        var xnas = new TradingCalendarProperties.Venue("America/New_York", "17:00", null, List.of("2026-12-25"),
                List.of(new TradingCalendarProperties.EarlyClose("2026-11-27", "14:00")), null);
        var xswx = new TradingCalendarProperties.Venue("Europe/Zurich", "17:30", null, null, null, null);
        calendars = TradingCalendars.from(new TradingCalendarProperties("XNAS", Map.of("XNAS", xnas, "XSWX", xswx)), "17:00", "UTC");
        when(leadership.holds(Role.SCHEDULER)).thenReturn(true);
    }

    @BeforeEach
    void attach() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(logs);
    }

    private static Instant at(String localDateTime, ZoneId zone) {
        return LocalDateTime.parse(localDateTime).atZone(zone).toInstant();
    }

    private EndOfDayScheduler schedulerAt(Instant now) {
        return new EndOfDayScheduler(endOfDayService, orderExpiryService, leadership, Clock.fixed(now, ZoneOffset.UTC),
                calendars, 60_000);
    }

    private TradingCalendar venue(String mic) {
        return calendars.venue(mic).orElseThrow();
    }

    @Test
    void noRunOnHolidayOrWeekendThenRunsOnNextTradingDay() {
        schedulerAt(at("2026-12-25T17:00", NY)).endOfDay(venue("XNAS"), FIVE);
        schedulerAt(at("2026-12-26T17:00", NY).minusMillis(5)).endOfDay(venue("XNAS"), FIVE);

        verifyNoInteractions(endOfDayService);
        assertThat(logs.list).filteredOn(e -> e.getLevel() == Level.INFO).extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(m -> assertThat(m).contains("XNAS").contains("has no session on 2026-12-25"))
                .anySatisfy(m -> assertThat(m).contains("XNAS").contains("has no session on 2026-12-26"));

        schedulerAt(at("2026-12-28T17:00", NY).plusMillis(5)).endOfDay(venue("XNAS"), FIVE);

        verify(endOfDayService).run(Instant.parse("2026-12-28T22:00:00Z"));
    }

    @Test
    void earlyCloseRunsOnlyAtTheEarlyTime() {
        schedulerAt(at("2026-11-27T17:00", NY)).endOfDay(venue("XNAS"), FIVE);
        schedulerAt(at("2026-11-30T14:00", NY)).endOfDay(venue("XNAS"), TWO);
        verifyNoInteractions(endOfDayService);

        schedulerAt(at("2026-11-27T14:00", NY)).endOfDay(venue("XNAS"), TWO);
        verify(endOfDayService).run(at("2026-11-27T14:00", NY));
    }

    @Test
    void anotherVenueRunsForItsOwnOrders() {
        schedulerAt(at("2026-12-25T17:30", ZURICH)).endOfDay(venue("XSWX"), LocalTime.of(17, 30));

        verify(endOfDayService).run("XSWX", at("2026-12-25T17:30", ZURICH));
    }

    @Test
    void schedulesOneTriggerPerVenueAndTime() throws Exception {
        EndOfDayScheduler scheduler = schedulerAt(at("2026-12-02T12:00", NY));

        assertThat(scheduler.triggers()).containsExactlyInAnyOrder(
                new EndOfDayScheduler.VenueTrigger("XNAS", TWO, NY),
                new EndOfDayScheduler.VenueTrigger("XNAS", FIVE, NY),
                new EndOfDayScheduler.VenueTrigger("XSWX", LocalTime.of(17, 30), ZURICH));
        assertEquals("0 0 14 * * *", new EndOfDayScheduler.VenueTrigger("XNAS", TWO, NY).cron());
        assertEquals("0 0 17 * * *", scheduler.cronExpression(), "the default venue's regular trigger");
        assertEquals(NY, scheduler.zone());

        scheduler.start();
        try {
            String name = scheduler.taskScheduler().submit(() -> Thread.currentThread().getName()).get();
            assertTrue(name.startsWith("end-of-day-"), name);
        } finally {
            scheduler.stop();
        }
    }

    @Test
    void aFollowerRunsNothing() {
        when(leadership.holds(Role.SCHEDULER)).thenReturn(false);

        schedulerAt(at("2026-12-28T17:00", NY)).endOfDay(venue("XNAS"), FIVE);
        schedulerAt(at("2026-12-28T17:30", ZURICH)).endOfDay(venue("XSWX"), LocalTime.of(17, 30));

        verifyNoInteractions(endOfDayService);
        verify(endOfDayService, org.mockito.Mockito.never()).run(any(), any());
    }
}
