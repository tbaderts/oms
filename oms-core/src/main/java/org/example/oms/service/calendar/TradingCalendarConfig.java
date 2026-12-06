package org.example.oms.service.calendar;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The trading calendars (SPEC-0104), from {@code oms.trading-calendar} and, for the default venue,
 * {@code oms.end-of-day.time} / {@code zone}. An invalid calendar fails the bean, and so startup,
 * with a message naming the property.
 */
@Configuration
@EnableConfigurationProperties(TradingCalendarProperties.class)
public class TradingCalendarConfig {

    @Bean
    public TradingCalendars tradingCalendars(
            TradingCalendarProperties properties,
            @Value("${oms.end-of-day.time:17:00}") String endOfDayTime,
            @Value("${oms.end-of-day.zone:America/New_York}") String endOfDayZone) {
        return TradingCalendars.from(properties, endOfDayTime, endOfDayZone);
    }
}
