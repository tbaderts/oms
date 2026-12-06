package org.example.oms.service.endofday;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.example.common.model.TimeInForce;
import org.example.oms.service.calendar.TradingCalendar;
import org.example.oms.service.calendar.TradingCalendars;
import org.example.oms.service.calendar.VenueResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * When an order may be expired (SPEC-0089): every order carries an {@code expireTime}, computed from
 * its time in force when it is created, and expiry is driven by that alone.
 *
 * <ul>
 *   <li>DAY, no time in force (the FIX default) and the session-bound ones (IOC, FOK, at the
 *       opening, at the close, good till crossing): the end of the first session of the order's
 *       venue at or after the order was received (SPEC-0104), skipping the venue's non-trading days
 *       and honouring its early closes.</li>
 *   <li>GOOD_TILL_DATE: the client's expire time, even on a holiday. Without one (only legacy
 *       orders: a new one is refused) there is none, and the expiry poll treats the order as due
 *       (SPEC-0093).</li>
 *   <li>GOOD_TILL_CANCEL: withdrawn (SPEC-0093). Validation refuses it before this is reached.</li>
 * </ul>
 *
 * <p>The order's venue is resolved by {@link VenueResolver}: exDestination, else securityExchange,
 * else the default venue. The methods without a venue mean the default venue.
 */
@Component
public class ExpireTimePolicy {

    private final TradingCalendars calendars;
    private final VenueResolver venueResolver;

    @Autowired
    public ExpireTimePolicy(TradingCalendars calendars, VenueResolver venueResolver) {
        this.calendars = calendars;
        this.venueResolver = venueResolver;
    }

    /** One venue on which every calendar day trades, ending at {@code time} in {@code zone}: the OMS before SPEC-0104. */
    public ExpireTimePolicy(String time, ZoneId zone) {
        this(TradingCalendars.everyDay("XNAS", EndOfDayTimes.parse(time), zone));
    }

    private ExpireTimePolicy(TradingCalendars calendars) {
        this(calendars, new VenueResolver(calendars, new SimpleMeterRegistry()));
    }

    /**
     * The expire time of an order with this time in force received at {@code receivedAt}, on the
     * default venue; for GOOD_TILL_DATE the client's, which may be null on a legacy order.
     *
     * @throws IllegalArgumentException for GOOD_TILL_CANCEL, which is not supported (SPEC-0093)
     */
    public Instant expireTimeFor(TimeInForce timeInForce, Instant clientExpireTime, Instant receivedAt) {
        return expireTimeFor(timeInForce, clientExpireTime, receivedAt, calendars.defaultVenue());
    }

    /**
     * The expire time of this order, from the calendar of its venue (SPEC-0104); for GOOD_TILL_DATE
     * the client's. An unknown venue is logged with the order id and falls back to the default venue.
     *
     * @throws IllegalArgumentException for GOOD_TILL_CANCEL, which is not supported (SPEC-0093)
     */
    public Instant expireTimeFor(TimeInForce timeInForce, Instant clientExpireTime, Instant receivedAt,
            String orderId, String exDestination, String securityExchange) {
        if (timeInForce == TimeInForce.GOOD_TILL_DATE) {
            return clientExpireTime;
        }
        if (timeInForce == TimeInForce.GOOD_TILL_CANCEL) {
            throw new IllegalArgumentException("GOOD_TILL_CANCEL is not supported");
        }
        return expireTimeFor(timeInForce, clientExpireTime, receivedAt,
                venueResolver.resolve(orderId, exDestination, securityExchange));
    }

    private static Instant expireTimeFor(TimeInForce timeInForce, Instant clientExpireTime, Instant receivedAt,
            TradingCalendar venue) {
        if (timeInForce == null) {
            return venue.nextSessionEnd(receivedAt);
        }
        return switch (timeInForce) {
            case GOOD_TILL_DATE -> clientExpireTime;
            case GOOD_TILL_CANCEL -> throw new IllegalArgumentException("GOOD_TILL_CANCEL is not supported");
            case DAY, IMMEDIATE_OR_CANCEL, FILL_OR_KILL, AT_THE_OPENING, AT_THE_CLOSE, GOOD_TILL_CROSSING ->
                    venue.nextSessionEnd(receivedAt);
        };
    }

    /** The default venue's regular end-of-day cutoff on this calendar date in its zone. */
    public Instant cutoffOn(LocalDate date) {
        TradingCalendar venue = calendars.defaultVenue();
        return ZonedDateTime.of(date, venue.endOfDay(), venue.zone()).toInstant();
    }

    /** The end of the default venue's first session at or after {@code t}. */
    public Instant nextCutoff(Instant t) {
        return calendars.defaultVenue().nextSessionEnd(t);
    }
}
