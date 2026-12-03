package org.example.oms.service.endofday;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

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
}
