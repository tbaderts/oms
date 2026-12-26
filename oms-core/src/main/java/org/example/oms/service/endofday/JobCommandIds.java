package org.example.oms.service.endofday;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import org.example.oms.model.CommandLogEntry;

/** The command ids of the scheduled jobs: one per order, step and UTC day, so a repeated run is a repeat. */
final class JobCommandIds {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE.withZone(ZoneOffset.UTC);

    private JobCommandIds() {}

    /**
     * {@code <step>-<orderId>-<day>}. A long order id is cut so that the id fits its column (SPEC-0150): a
     * command id is unique per order, so nothing is lost by it.
     */
    static String of(String step, String orderId, Instant now) {
        String day = "-" + DAY.format(now);
        int room = CommandLogEntry.MAX_ID_LENGTH - step.length() - 1 - day.length();
        return step + "-" + (orderId.length() <= room ? orderId : orderId.substring(0, room)) + day;
    }
}
