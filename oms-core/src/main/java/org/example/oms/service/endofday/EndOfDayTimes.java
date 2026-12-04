package org.example.oms.service.endofday;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.stream.Stream;

/** Reads {@code oms.end-of-day.time}, shared by the scheduler and the expire-time policy. */
final class EndOfDayTimes {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("H:mm");

    private EndOfDayTimes() {}

    /**
     * {@code H:mm}, e.g. {@code 17:00} or {@code 9:05}. In YAML the value must be quoted: unquoted
     * {@code 16:30} is read as a base-60 number.
     */
    static LocalTime parse(String value) {
        try {
            return LocalTime.parse(value.trim(), TIME);
        } catch (DateTimeParseException | NullPointerException e) {
            throw new IllegalArgumentException(
                    "oms.end-of-day.time must be a time of day as H:mm (quote it in YAML), was: " + value, e);
        }
    }

    /**
     * The end-of-day cutoff nearest to {@code t}: the one a trigger firing at {@code t} was scheduled
     * for, whether it fired a little early or late (SPEC-0093). Today's, yesterday's and tomorrow's
     * cutoffs are the candidates, so a cutoff near midnight is found too.
     */
    static Instant nearestCutoff(Instant t, LocalTime time, ZoneId zone) {
        LocalDate day = t.atZone(zone).toLocalDate();
        return Stream.of(day.minusDays(1), day, day.plusDays(1))
                .map(date -> ZonedDateTime.of(date, time, zone).toInstant())
                .min(Comparator.comparing(cutoff -> Duration.between(cutoff, t).abs()))
                .orElseThrow();
    }
}
