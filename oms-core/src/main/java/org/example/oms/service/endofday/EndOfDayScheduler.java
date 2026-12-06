package org.example.oms.service.endofday;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.example.oms.service.calendar.TradingCalendar;
import org.example.oms.service.calendar.TradingCalendars;
import org.example.oms.service.leadership.Leadership;
import org.example.oms.service.leadership.Role;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

/**
 * Runs the order expiry and end of day on their schedules (SPEC-0029, SPEC-0104).
 *
 * <ul>
 *   <li>The expiry poll every {@code oms.end-of-day.gtd-poll-interval-ms} (default one minute): every
 *       open order whose expireTime has passed (SPEC-0089; the name is from when only GTD was polled).</li>
 *   <li>End of day per venue (SPEC-0104), at the venue's end-of-day time in its zone: one trigger per
 *       venue and distinct end-of-day time (its regular one and its early-close times). When a trigger
 *       fires it runs only if that day is one of the venue's trading days and that day's end of day is
 *       the trigger's time; on a non-trading day it logs that the venue has no session. Each run
 *       expires and closes only that venue's orders.</li>
 * </ul>
 *
 * <p>Both run on this component's own thread, not on Spring's shared scheduler: that one has a
 * single thread, which also drains the outbox, and a long end of day must not hold up the Kafka
 * messages of live trading.
 *
 * <p>Of several instances, only the one holding the scheduler leadership runs them (SPEC-0048); the
 * others skip each run. Command-id dedup still guards a run that overlaps a leadership change.
 *
 * <p>Off with {@code oms.end-of-day.enabled=false}, as in the tests, which call the services
 * directly.
 */
@Component
@Slf4j
@ConditionalOnProperty(prefix = "oms.end-of-day", name = "enabled", havingValue = "true", matchIfMissing = true)
public class EndOfDayScheduler {

    /** One end-of-day trigger: a venue's end-of-day time in its zone. */
    record VenueTrigger(String venue, LocalTime time, ZoneId zone) {

        String cron() {
            return "0 " + time.getMinute() + " " + time.getHour() + " * * *";
        }
    }

    private final EndOfDayService endOfDayService;
    private final OrderExpiryService orderExpiryService;
    private final Leadership leadership;
    private final Clock clock;
    private final TradingCalendars calendars;
    private final Duration gtdPollInterval;
    private final ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();

    @Autowired
    public EndOfDayScheduler(
            EndOfDayService endOfDayService,
            OrderExpiryService orderExpiryService,
            Leadership leadership,
            Clock clock,
            TradingCalendars calendars,
            @Value("${oms.end-of-day.gtd-poll-interval-ms:60000}") long gtdPollIntervalMs) {
        this.endOfDayService = endOfDayService;
        this.orderExpiryService = orderExpiryService;
        this.leadership = leadership;
        this.clock = clock;
        this.calendars = calendars;
        this.gtdPollInterval = Duration.ofMillis(gtdPollIntervalMs);
        taskScheduler.setPoolSize(1);
        taskScheduler.setThreadNamePrefix("end-of-day-");
    }

    /** One venue on which every calendar day trades, ending at {@code time} in {@code zone}: the OMS before SPEC-0104. */
    public EndOfDayScheduler(
            EndOfDayService endOfDayService,
            OrderExpiryService orderExpiryService,
            Leadership leadership,
            Clock clock,
            String time,
            ZoneId zone,
            long gtdPollIntervalMs) {
        this(endOfDayService, orderExpiryService, leadership, clock,
                TradingCalendars.everyDay("XNAS", EndOfDayTimes.parse(time), zone), gtdPollIntervalMs);
    }

    @PostConstruct
    void start() {
        taskScheduler.initialize();
        for (VenueTrigger trigger : triggers()) {
            TradingCalendar venue = calendars.venue(trigger.venue()).orElseThrow();
            taskScheduler.schedule(() -> endOfDay(venue, trigger.time()), new CronTrigger(trigger.cron(), trigger.zone()));
            log.info("End of day of venue {} scheduled at {} {}", trigger.venue(), trigger.time(), trigger.zone());
        }
        taskScheduler.scheduleWithFixedDelay(this::expireDue, gtdPollInterval);
        log.info("Expiry poll every {}", gtdPollInterval);
    }

    @PreDestroy
    void stop() {
        taskScheduler.shutdown();
    }

    /** Every end-of-day trigger: one per venue and distinct end-of-day time. */
    List<VenueTrigger> triggers() {
        List<VenueTrigger> triggers = new ArrayList<>();
        for (TradingCalendar venue : calendars.all()) {
            for (LocalTime time : venue.endOfDayTimes()) {
                triggers.add(new VenueTrigger(venue.mic(), time, venue.zone()));
            }
        }
        return triggers;
    }

    /** The default venue's end of day at its regular time. */
    void endOfDay() {
        TradingCalendar venue = calendars.defaultVenue();
        endOfDay(venue, venue.endOfDay());
    }

    /** A venue's trigger for this end-of-day time has fired. */
    void endOfDay(TradingCalendar venue, LocalTime time) {
        if (!leadership.holds(Role.SCHEDULER)) {
            log.debug("End of day skipped: another instance is the scheduler leader");
            return;
        }
        try {
            // The cutoff it was scheduled for, not the instant it fired: a trigger a few milliseconds
            // early would otherwise miss the orders due at the cutoff (SPEC-0093 F3).
            Instant cutoff = EndOfDayTimes.nearestCutoff(clock.instant(), time, venue.zone());
            LocalDate date = cutoff.atZone(venue.zone()).toLocalDate();
            if (!venue.isTradingDay(date)) {
                log.info("End of day skipped: venue {} has no session on {}", venue.mic(), date);
                return;
            }
            if (!venue.endOfDayOn(date).equals(time)) {
                log.debug("End of day skipped: venue {}'s session on {} ends at {}, not {}",
                        venue.mic(), date, venue.endOfDayOn(date), time);
                return;
            }
            if (calendars.isDefault(venue.mic())) {
                endOfDayService.run(cutoff);
            } else {
                endOfDayService.run(venue.mic(), cutoff);
            }
        } catch (RuntimeException e) {
            log.error("End of day of venue {} failed", venue.mic(), e);
        }
    }

    void expireDue() {
        if (!leadership.holds(Role.SCHEDULER)) {
            log.debug("Expiry poll skipped: another instance is the scheduler leader");
            return;
        }
        try {
            orderExpiryService.expireDue(clock.instant());
        } catch (RuntimeException e) {
            log.error("Expiry poll failed", e);
        }
    }

    /** The default venue's regular end-of-day trigger. */
    String cronExpression() {
        TradingCalendar venue = calendars.defaultVenue();
        return new VenueTrigger(venue.mic(), venue.endOfDay(), venue.zone()).cron();
    }

    ZoneId zone() {
        return calendars.defaultVenue().zone();
    }

    ThreadPoolTaskScheduler taskScheduler() {
        return taskScheduler;
    }
}
