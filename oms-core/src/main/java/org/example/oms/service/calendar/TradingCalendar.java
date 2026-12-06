package org.example.oms.service.calendar;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;

/**
 * One venue's trading calendar (SPEC-0104): which days it trades and when its session ends for the
 * OMS, in the venue's own time zone. Pure date arithmetic; built and validated by
 * {@link TradingCalendars}.
 *
 * @param mic                   the venue's MIC, upper case
 * @param zone                  the venue's time zone
 * @param endOfDay              the OMS end-of-day time on a regular trading day
 * @param nonTradingDays        weekdays without a session (usually Saturday and Sunday)
 * @param holidays              dates without a session
 * @param earlyCloses           trading dates whose session ends earlier, with that day's end-of-day time
 * @param holidaysCoveredUntil  the last date the holiday data covers, or null when not stated
 */
public record TradingCalendar(
        String mic,
        ZoneId zone,
        LocalTime endOfDay,
        Set<DayOfWeek> nonTradingDays,
        Set<LocalDate> holidays,
        Map<LocalDate, LocalTime> earlyCloses,
        LocalDate holidaysCoveredUntil) {

    /** How far {@link #nextSessionEnd} looks ahead; unreachable once validation has passed. */
    static final int MAX_DAYS_AHEAD = 400;

    public TradingCalendar {
        nonTradingDays = Set.copyOf(nonTradingDays);
        holidays = Set.copyOf(holidays);
        earlyCloses = Map.copyOf(earlyCloses);
    }

    /** A venue on which every calendar day is a trading day: the OMS before SPEC-0104. */
    public static TradingCalendar everyDay(String mic, LocalTime endOfDay, ZoneId zone) {
        return new TradingCalendar(mic, zone, endOfDay, Set.of(), Set.of(), Map.of(), null);
    }

    /** Whether the venue has a session on this date: not a non-trading weekday and not a holiday. */
    public boolean isTradingDay(LocalDate date) {
        return !nonTradingDays.contains(date.getDayOfWeek()) && !holidays.contains(date);
    }

    /** The end-of-day time on this date: its early close, else the regular one. */
    public LocalTime endOfDayOn(LocalDate date) {
        return earlyCloses.getOrDefault(date, endOfDay);
    }

    /** The end of the session on this date, or empty when the venue does not trade that day. */
    public Optional<Instant> sessionEnd(LocalDate date) {
        if (!isTradingDay(date)) {
            return Optional.empty();
        }
        return Optional.of(ZonedDateTime.of(date, endOfDayOn(date), zone).toInstant());
    }

    /**
     * The end of the first session at or after {@code t}: the first trading day on or after the
     * date of {@code t} in the venue's zone whose session end is not before {@code t}.
     */
    public Instant nextSessionEnd(Instant t) {
        LocalDate date = t.atZone(zone).toLocalDate();
        for (int i = 0; i <= MAX_DAYS_AHEAD; i++) {
            Optional<Instant> end = sessionEnd(date.plusDays(i));
            if (end.isPresent() && !end.get().isBefore(t)) {
                return end.get();
            }
        }
        throw new IllegalStateException("Venue " + mic + " has no session within " + MAX_DAYS_AHEAD + " days of " + t);
    }

    /** Every end-of-day time the venue uses: the regular one and each distinct early-close time. */
    public Set<LocalTime> endOfDayTimes() {
        Set<LocalTime> times = new TreeSet<>(earlyCloses.values());
        times.add(endOfDay);
        return times;
    }

    /** Days of holiday data left from {@code today}; empty when the coverage is not stated. */
    public OptionalLong coverageDays(LocalDate today) {
        return holidaysCoveredUntil == null
                ? OptionalLong.empty()
                : OptionalLong.of(ChronoUnit.DAYS.between(today, holidaysCoveredUntil));
    }
}
