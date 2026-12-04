package org.example.oms.service.endofday;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.example.common.model.TimeInForce;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * When an order may be expired (SPEC-0089): every order carries an {@code expireTime}, computed from
 * its time in force when it is created, and expiry is driven by that alone.
 *
 * <ul>
 *   <li>DAY, no time in force (the FIX default) and the session-bound ones (IOC, FOK, at the
 *       opening, at the close, good till crossing): the first end-of-day cutoff at or after the
 *       order was received.</li>
 *   <li>GOOD_TILL_DATE: the client's expire time. Without one (only legacy orders: a new one is
 *       refused) there is none, and the expiry poll treats the order as due (SPEC-0093).</li>
 *   <li>GOOD_TILL_CANCEL: withdrawn (SPEC-0093). Validation refuses it before this is reached.</li>
 * </ul>
 *
 * <p>The cutoff is {@code oms.end-of-day.time} in {@code oms.end-of-day.zone}, the same instant end
 * of day runs at; there is no trading calendar.
 */
@Component
public class ExpireTimePolicy {

    private final LocalTime cutoffTime;
    private final ZoneId zone;

    public ExpireTimePolicy(
            @Value("${oms.end-of-day.time:17:00}") String time,
            @Value("${oms.end-of-day.zone:America/New_York}") ZoneId zone) {
        this.cutoffTime = EndOfDayTimes.parse(time);
        this.zone = zone;
    }

    /**
     * The expire time of an order with this time in force received at {@code receivedAt}; for
     * GOOD_TILL_DATE the client's, which may be null on a legacy order.
     *
     * @throws IllegalArgumentException for GOOD_TILL_CANCEL, which is not supported (SPEC-0093)
     */
    public Instant expireTimeFor(TimeInForce timeInForce, Instant clientExpireTime, Instant receivedAt) {
        if (timeInForce == null) {
            return nextCutoff(receivedAt);
        }
        return switch (timeInForce) {
            case GOOD_TILL_DATE -> clientExpireTime;
            case GOOD_TILL_CANCEL -> throw new IllegalArgumentException("GOOD_TILL_CANCEL is not supported");
            case DAY, IMMEDIATE_OR_CANCEL, FILL_OR_KILL, AT_THE_OPENING, AT_THE_CLOSE, GOOD_TILL_CROSSING ->
                    nextCutoff(receivedAt);
        };
    }

    /** The end-of-day cutoff on this calendar date in the zone. */
    public Instant cutoffOn(LocalDate date) {
        return ZonedDateTime.of(date, cutoffTime, zone).toInstant();
    }

    /** The first end-of-day cutoff at or after {@code t}. */
    public Instant nextCutoff(Instant t) {
        LocalDate day = t.atZone(zone).toLocalDate();
        Instant cutoff = cutoffOn(day);
        return cutoff.isBefore(t) ? cutoffOn(day.plusDays(1)) : cutoff;
    }
}
