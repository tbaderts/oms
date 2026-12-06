package org.example.oms.service.calendar;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * SPEC-0104 design D3: on the test classpath, {@code trading-calendar.yml} is the test copy, which
 * configures no venue, so every Spring test runs on the every-day calendar unless it sets its own.
 */
class TradingCalendarTestClasspathTest {

    @Test
    void testClasspathHasNoShippedVenues() throws IOException {
        ClassPathResource resource = new ClassPathResource("trading-calendar.yml");
        assertTrue(resource.exists());
        assertTrue(resource.getURL().toString().contains("/test/"), "the test copy shadows the shipped one: " + resource.getURL());
        TradingCalendarProperties properties = ShippedTradingCalendarTest.bind(resource);
        assertNull(properties.venues(), "the test copy configures no venue");
    }
}
