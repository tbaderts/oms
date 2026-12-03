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
 *       refused), the GOOD_TILL_CANCEL rule, which is how such an order used to behave.</li>
 *   <li>GOOD_TILL_CANCEL: the cutoff on the received day plus {@code oms.expiry.gtc-max-days}.</li>
 * </ul>
 *
 * <p>The cutoff is {@code oms.end-of-day.time} in {@code oms.end-of-day.zone}, the same instant end
 * of day runs at; there is no trading calendar.
 */
@Component
public class ExpireTimePolicy {

    private final LocalTime cutoffTime;
    private final ZoneId zone;
    private final int gtcMaxDays;

    public ExpireTimePolicy(
            @Value("${oms.end-of-day.time:17:00}") String time,
            @Value("${oms.end-of-day.zone:America/New_York}") ZoneId zone,
            @Value("${oms.expiry.gtc-max-days:365}") int gtcMaxDays) {
        if (gtcMaxDays < 1) {
            throw new IllegalArgumentException("oms.expiry.gtc-max-days must be at least 1, was: " + gtcMaxDays);
        }
        this.cutoffTime = EndOfDayTimes.parse(time);
        this.zone = zone;
        this.gtcMaxDays = gtcMaxDays;
    }

    /** The expire time of an order with this time in force received at {@code receivedAt}. */
    public Instant expireTimeFor(TimeInForce timeInForce, Instant clientExpireTime, Instant receivedAt) {
        if (timeInForce == null) {
            return nextCutoff(receivedAt);
        }
        return switch (timeInForce) {
            case GOOD_TILL_DATE -> clientExpireTime != null ? clientExpireTime : gtcExpireTime(receivedAt);
            case GOOD_TILL_CANCEL -> gtcExpireTime(receivedAt);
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

    private Instant gtcExpireTime(Instant receivedAt) {
        return cutoffOn(receivedAt.atZone(zone).toLocalDate().plusDays(gtcMaxDays));
    }
}
