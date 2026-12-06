package org.example.oms.service.calendar;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;


/**
 * Every venue's trading calendar and the default venue (SPEC-0104), built from
 * {@link TradingCalendarProperties} and validated: an invalid calendar throws an
 * {@link IllegalArgumentException} naming the property, which stops oms-core at startup.
 */
public final class TradingCalendars {

    static final String PREFIX = "oms.trading-calendar";
    static final String DEFAULT_VENUE = "XNAS";
    private static final Set<DayOfWeek> WEEKEND = EnumSet.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY);

    private final Map<String, TradingCalendar> venues;
    private final TradingCalendar defaultVenue;

    private TradingCalendars(Map<String, TradingCalendar> venues, String defaultMic) {
        this.venues = Map.copyOf(venues);
        this.defaultVenue = venues.get(defaultMic);
    }

    /** One venue on which every calendar day trades: the OMS before SPEC-0104. */
    public static TradingCalendars everyDay(String mic, LocalTime endOfDay, ZoneId zone) {
        String key = normalise(mic);
        return new TradingCalendars(Map.of(key, TradingCalendar.everyDay(key, endOfDay, zone)), key);
    }

    /**
     * The calendars of the configuration. {@code endOfDayTime} / {@code endOfDayZone} are
     * {@code oms.end-of-day.time} / {@code zone}: the default venue's when it sets none, and the only
     * venue's, trading every day, when no venue is configured.
     */
    public static TradingCalendars from(TradingCalendarProperties properties, String endOfDayTime, String endOfDayZone) {
        String defaultMic = properties != null && properties.defaultVenue() != null && !properties.defaultVenue().isBlank()
                ? normalise(properties.defaultVenue()) : DEFAULT_VENUE;
        Map<String, TradingCalendarProperties.Venue> configured = new LinkedHashMap<>();
        if (properties != null && properties.venues() != null) {
            properties.venues().forEach((mic, venue) -> configured.put(normalise(mic), venue));
        }
        if (configured.isEmpty()) {
            return everyDay(defaultMic, parseTime(endOfDayTime, "oms.end-of-day.time"),
                    zone(endOfDayZone, "oms.end-of-day.zone"));
        }
        if (!configured.containsKey(defaultMic)) {
            throw new IllegalArgumentException(PREFIX + ".default-venue is " + defaultMic
                    + ", which is not one of the configured venues " + new TreeSet<>(configured.keySet()));
        }
        Map<String, TradingCalendar> calendars = new HashMap<>();
        configured.forEach((mic, venue) -> calendars.put(mic,
                venue(mic, venue, mic.equals(defaultMic), endOfDayTime, endOfDayZone)));
        return new TradingCalendars(calendars, defaultMic);
    }

    private static TradingCalendar venue(String mic, TradingCalendarProperties.Venue venue, boolean isDefault,
            String endOfDayTime, String endOfDayZone) {
        String at = PREFIX + ".venues." + mic + ".";
        TradingCalendarProperties.Venue v = venue != null ? venue
                : new TradingCalendarProperties.Venue(null, null, null, null, null, null);

        ZoneId zone = v.zone() != null || !isDefault
                ? zone(v.zone(), at + "zone") : zone(endOfDayZone, "oms.end-of-day.zone");
        LocalTime endOfDay = v.endOfDayTime() != null || !isDefault
                ? parseTime(v.endOfDayTime(), at + "end-of-day-time")
                : parseTime(endOfDayTime, "oms.end-of-day.time");

        Set<DayOfWeek> nonTradingDays = EnumSet.noneOf(DayOfWeek.class);
        if (v.nonTradingDays() == null) {
            nonTradingDays.addAll(WEEKEND);
        } else {
            for (int i = 0; i < v.nonTradingDays().size(); i++) {
                String day = v.nonTradingDays().get(i);
                try {
                    nonTradingDays.add(DayOfWeek.valueOf(day.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException | NullPointerException e) {
                    throw new IllegalArgumentException(at + "non-trading-days[" + i + "] must be a day of the week "
                            + "such as SATURDAY, was: " + day, e);
                }
            }
        }
        if (nonTradingDays.size() == DayOfWeek.values().length) {
            throw new IllegalArgumentException(at + "non-trading-days names every day of the week: the venue would never trade");
        }

        Set<LocalDate> holidays = new HashSet<>();
        List<String> holidayValues = v.holidays() != null ? v.holidays() : List.of();
        for (int i = 0; i < holidayValues.size(); i++) {
            holidays.add(date(holidayValues.get(i), at + "holidays[" + i + "]"));
        }

        Map<LocalDate, LocalTime> earlyCloses = new HashMap<>();
        List<TradingCalendarProperties.EarlyClose> closes = v.earlyCloses() != null ? v.earlyCloses() : List.of();
        for (int i = 0; i < closes.size(); i++) {
            TradingCalendarProperties.EarlyClose close = closes.get(i);
            String property = at + "early-closes[" + i + "]";
            LocalDate date = date(close != null ? close.date() : null, property + ".date");
            LocalTime time = parseTime(close.time(), property + ".time");
            if (nonTradingDays.contains(date.getDayOfWeek()) || holidays.contains(date)) {
                throw new IllegalArgumentException(property + ".date " + date + " is not a trading day of " + mic
                        + " (a " + date.getDayOfWeek() + (holidays.contains(date) ? " and a holiday" : "") + ")");
            }
            earlyCloses.put(date, time);
        }

        LocalDate coveredUntil = v.holidaysCoveredUntil() != null
                ? date(v.holidaysCoveredUntil(), at + "holidays-covered-until") : null;
        return new TradingCalendar(mic, zone, endOfDay, nonTradingDays, holidays, earlyCloses, coveredUntil);
    }

    private static final java.time.format.DateTimeFormatter TIME = java.time.format.DateTimeFormatter.ofPattern("H:mm");

    /**
     * A time of day as {@code H:mm}, e.g. {@code 17:00} or {@code 9:05}; a failure names {@code property}.
     * In YAML the value must be quoted: unquoted {@code 16:30} is read as a base-60 number.
     */
    public static LocalTime parseTime(String value, String property) {
        try {
            return LocalTime.parse(value.trim(), TIME);
        } catch (DateTimeParseException | NullPointerException e) {
            throw new IllegalArgumentException(
                    property + " must be a time of day as H:mm (quote it in YAML), was: " + value, e);
        }
    }

    private static ZoneId zone(String value, String property) {
        try {
            return ZoneId.of(value.trim());
        } catch (DateTimeException | NullPointerException e) {
            throw new IllegalArgumentException(property + " must be a time zone such as America/New_York, was: " + value, e);
        }
    }

    private static LocalDate date(String value, String property) {
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException | NullPointerException e) {
            throw new IllegalArgumentException(property + " must be a date as yyyy-MM-dd, was: " + value, e);
        }
    }

    /** A MIC as compared: trimmed and upper case. */
    static String normalise(String mic) {
        return mic.trim().toUpperCase(Locale.ROOT);
    }

    /** The default venue's calendar. */
    public TradingCalendar defaultVenue() {
        return defaultVenue;
    }

    /** The calendar of this MIC (any case), if one is configured. */
    public Optional<TradingCalendar> venue(String mic) {
        return mic == null || mic.isBlank() ? Optional.empty() : Optional.ofNullable(venues.get(normalise(mic)));
    }

    /** Every venue's calendar. */
    public Collection<TradingCalendar> all() {
        return venues.values();
    }

    /** Whether this is the default venue. */
    public boolean isDefault(String mic) {
        return defaultVenue.mic().equals(normalise(mic));
    }

    /** The MICs of the configured venues other than the default, sorted. */
    public Set<String> others() {
        Set<String> others = new TreeSet<>(venues.keySet());
        others.remove(defaultVenue.mic());
        return others;
    }
}
