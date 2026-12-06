package org.example.oms.service.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** SPEC-0104 AC-7: an invalid calendar stops startup naming the property; none configured is today's behaviour. */
class TradingCalendarConfigTest {

    private static final String XNAS = "oms.trading-calendar.venues.XNAS.";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TradingCalendarConfig.class);

    private static final String[] VALID_XNAS = {
            "oms.trading-calendar.default-venue=XNAS",
            XNAS + "zone=America/New_York",
            XNAS + "end-of-day-time=17:00",
            XNAS + "holidays[0]=2026-12-25"};

    private void assertFailsNaming(String property, String... properties) {
        runner.withPropertyValues(VALID_XNAS).withPropertyValues(properties).run(context -> {
            assertThat(context).hasFailed();
            assertThat(calendarError(context.getStartupFailure())).contains(property);
        });
    }

    /** The message of the IllegalArgumentException the calendar threw, wherever it is in the cause chain. */
    static String calendarError(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof IllegalArgumentException && t.getStackTrace().length > 0
                    && t.getStackTrace()[0].getClassName().startsWith("org.example.oms")) {
                return t.getMessage();
            }
        }
        throw new AssertionError("no calendar error in " + failure, failure);
    }

    @Test
    void invalidCalendarFailsStartupNamingTheProperty() {
        assertFailsNaming(XNAS + "zone", XNAS + "zone=Mars/Olympus");
        assertFailsNaming(XNAS + "end-of-day-time", XNAS + "end-of-day-time=5pm");
        assertFailsNaming("oms.trading-calendar.default-venue", "oms.trading-calendar.default-venue=XLON");
        assertFailsNaming(XNAS + "early-closes[0].date",
                XNAS + "early-closes[0].date=2026-12-26", XNAS + "early-closes[0].time=13:00"); // a Saturday
        assertFailsNaming(XNAS + "early-closes[0].date",
                XNAS + "early-closes[0].date=2026-12-25", XNAS + "early-closes[0].time=13:00"); // a holiday
        assertFailsNaming(XNAS + "early-closes[0].time",
                XNAS + "early-closes[0].date=2026-11-27", XNAS + "early-closes[0].time=2pm");
        assertFailsNaming(XNAS + "non-trading-days",
                XNAS + "non-trading-days=MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY,SATURDAY,SUNDAY");
        assertFailsNaming(XNAS + "non-trading-days[0]", XNAS + "non-trading-days=SAMEDI");
        assertFailsNaming(XNAS + "holidays[1]", XNAS + "holidays[1]=25.12.2026");
        assertFailsNaming(XNAS + "holidays-covered-until", XNAS + "holidays-covered-until=end of 2027");
        assertFailsNaming("oms.trading-calendar.venues.XSWX.zone", "oms.trading-calendar.venues.XSWX.end-of-day-time=17:30");
    }

    @Test
    void noVenuesGivesAnEveryDayDefaultVenue() {
        runner.withPropertyValues("oms.end-of-day.time=16:30", "oms.end-of-day.zone=Europe/Zurich").run(context -> {
            assertThat(context).hasNotFailed();
            TradingCalendars calendars = context.getBean(TradingCalendars.class);
            assertEquals(1, calendars.all().size());
            TradingCalendar venue = calendars.defaultVenue();
            assertEquals("XNAS", venue.mic());
            assertEquals(ZoneId.of("Europe/Zurich"), venue.zone());
            assertEquals(LocalTime.of(16, 30), venue.endOfDay());
            assertTrue(venue.isTradingDay(LocalDate.parse("2026-12-26")), "Saturday trades");
            assertTrue(venue.isTradingDay(LocalDate.parse("2026-12-25")), "no holidays");
            Instant zurichNoon = LocalDateTime.parse("2026-12-26T12:00").atZone(ZoneId.of("Europe/Zurich")).toInstant();
            assertEquals(LocalDateTime.parse("2026-12-26T16:30").atZone(ZoneId.of("Europe/Zurich")).toInstant(),
                    venue.nextSessionEnd(zurichNoon));
        });
    }

    @Test
    void noVenuesWithAnInvalidEndOfDayTimeNamesTheOldProperty() {
        runner.withPropertyValues("oms.end-of-day.time=5pm").run(context -> {
            assertThat(context).hasFailed();
            assertThat(calendarError(context.getStartupFailure())).contains("oms.end-of-day.time");
        });
        runner.withPropertyValues("oms.end-of-day.zone=Mars/Olympus").run(context -> {
            assertThat(context).hasFailed();
            assertThat(calendarError(context.getStartupFailure())).contains("oms.end-of-day.zone");
        });
    }

    @Test
    void defaultVenueFallsBackToTheEndOfDayTimeAndZoneAndAnEmptyListMeansEveryDayTrades() {
        runner.withPropertyValues("oms.end-of-day.time=16:00", "oms.end-of-day.zone=America/Chicago",
                "oms.trading-calendar.default-venue=xnas",
                "oms.trading-calendar.venues.xnas.holidays[0]=2026-12-25",
                "oms.trading-calendar.venues.XSIM.zone=America/New_York",
                "oms.trading-calendar.venues.XSIM.end-of-day-time=17:00",
                "oms.trading-calendar.venues.XSIM.non-trading-days=").run(context -> {
            assertThat(context).hasNotFailed();
            TradingCalendars calendars = context.getBean(TradingCalendars.class);
            TradingCalendar xnas = calendars.defaultVenue();
            assertEquals("XNAS", xnas.mic());
            assertEquals(ZoneId.of("America/Chicago"), xnas.zone());
            assertEquals(LocalTime.of(16, 0), xnas.endOfDay());
            assertThat(xnas.isTradingDay(LocalDate.parse("2026-12-26"))).as("weekend off by default").isFalse();
            TradingCalendar xsim = calendars.venue("xsim").orElseThrow();
            assertTrue(xsim.isTradingDay(LocalDate.parse("2026-12-26")), "[] = every day trades");
            assertEquals(java.util.Set.of("XSIM"), calendars.others());
        });
    }

    /** The compose stack configures XSIM through SPRING_APPLICATION_JSON, with an empty JSON list. */
    @Test
    void jsonConfigurationWithAnEmptyNonTradingDaysListBinds() {
        runner.withSystemProperties("spring.application.json={\"oms\":{\"trading-calendar\":{\"venues\":{\"XSIM\":"
                        + "{\"zone\":\"America/New_York\",\"end-of-day-time\":\"17:00\",\"non-trading-days\":[]}}}}}")
                .withInitializer(context -> new org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor()
                        .postProcessEnvironment(context.getEnvironment(), new org.springframework.boot.SpringApplication()))
                .withPropertyValues(VALID_XNAS)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    TradingCalendar xsim = context.getBean(TradingCalendars.class).venue("XSIM").orElseThrow();
                    assertTrue(xsim.isTradingDay(LocalDate.parse("2026-12-26")));
                    assertTrue(xsim.isTradingDay(LocalDate.parse("2026-12-25")));
                });
    }
}
