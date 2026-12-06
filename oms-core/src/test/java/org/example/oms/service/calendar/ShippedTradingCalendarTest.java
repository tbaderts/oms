package org.example.oms.service.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

/** SPEC-0104 AC-7: the calendar shipped in src/main/resources binds and validates. */
class ShippedTradingCalendarTest {

    /** Binds {@code oms.trading-calendar} from a YAML resource, as Spring Boot would. */
    static TradingCalendarProperties bind(Resource yaml) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load(yaml.getDescription(), yaml);
        sources.forEach(environment.getPropertySources()::addLast);
        return new Binder(ConfigurationPropertySources.get(environment))
                .bind("oms.trading-calendar", TradingCalendarProperties.class)
                .orElse(new TradingCalendarProperties(null, null));
    }

    @Test
    void shippedCalendarIsValid() throws IOException {
        TradingCalendarProperties properties = bind(new FileSystemResource(Path.of("src/main/resources/trading-calendar.yml")));
        TradingCalendars calendars = TradingCalendars.from(properties, "17:00", "America/New_York");

        TradingCalendar xnas = calendars.defaultVenue();
        assertEquals("XNAS", xnas.mic());
        assertEquals(1, calendars.all().size(), "no second venue is shipped");
        assertEquals(ZoneId.of("America/New_York"), xnas.zone());
        assertEquals(LocalTime.of(17, 0), xnas.endOfDay());
        assertFalse(xnas.isTradingDay(LocalDate.parse("2026-12-25")));
        assertFalse(xnas.isTradingDay(LocalDate.parse("2027-01-01")));
        assertFalse(xnas.isTradingDay(LocalDate.parse("2026-12-26")), "Saturday");
        assertTrue(xnas.isTradingDay(LocalDate.parse("2026-12-28")));
        assertEquals(LocalTime.of(14, 0), xnas.endOfDayOn(LocalDate.parse("2026-11-27")));
        assertEquals(LocalDate.parse("2027-12-31"), xnas.holidaysCoveredUntil());
        assertEquals(20, xnas.holidays().size(), "ten NYSE holidays a year, 2026 and 2027");
    }
}
