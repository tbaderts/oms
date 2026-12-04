package org.example.oms.service.endofday;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;

import org.example.oms.service.leadership.Leadership;
import org.example.oms.service.leadership.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

/**
 * Runs the order expiry and end of day on their schedules (SPEC-0029).
 *
 * <ul>
 *   <li>The expiry poll every {@code oms.end-of-day.gtd-poll-interval-ms} (default one minute): every
 *       open order whose expireTime has passed (SPEC-0089; the name is from when only GTD was polled).</li>
 *   <li>End of day once a day at {@code oms.end-of-day.time} ({@code H:mm}) in
 *       {@code oms.end-of-day.zone} (default 17:00 America/New_York, after the US close). There is
 *       no trading calendar: it runs every day.</li>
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

    private final EndOfDayService endOfDayService;
    private final OrderExpiryService orderExpiryService;
    private final Leadership leadership;
    private final Clock clock;
    private final LocalTime time;
    private final ZoneId zone;
    private final Duration gtdPollInterval;
    private final ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();

    public EndOfDayScheduler(
            EndOfDayService endOfDayService,
            OrderExpiryService orderExpiryService,
            Leadership leadership,
            Clock clock,
            @Value("${oms.end-of-day.time:17:00}") String time,
            @Value("${oms.end-of-day.zone:America/New_York}") ZoneId zone,
            @Value("${oms.end-of-day.gtd-poll-interval-ms:60000}") long gtdPollIntervalMs) {
        this.endOfDayService = endOfDayService;
        this.orderExpiryService = orderExpiryService;
        this.leadership = leadership;
        this.clock = clock;
        this.time = EndOfDayTimes.parse(time);
        this.zone = zone;
        this.gtdPollInterval = Duration.ofMillis(gtdPollIntervalMs);
        taskScheduler.setPoolSize(1);
        taskScheduler.setThreadNamePrefix("end-of-day-");
    }

    @PostConstruct
    void start() {
        taskScheduler.initialize();
        taskScheduler.schedule(this::endOfDay, new CronTrigger(cronExpression(), zone));
        taskScheduler.scheduleWithFixedDelay(this::expireDue, gtdPollInterval);
        log.info("End of day scheduled at {} {}; expiry poll every {}", time, zone, gtdPollInterval);
    }

    @PreDestroy
    void stop() {
        taskScheduler.shutdown();
    }

    void endOfDay() {
        if (!leadership.holds(Role.SCHEDULER)) {
            log.debug("End of day skipped: another instance is the scheduler leader");
            return;
        }
        try {
            // The cutoff it was scheduled for, not the instant it fired: a trigger a few milliseconds
            // early would otherwise miss the orders due at the cutoff (SPEC-0093 F3).
            endOfDayService.run(EndOfDayTimes.nearestCutoff(clock.instant(), time, zone));
        } catch (RuntimeException e) {
            log.error("End of day failed", e);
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

    String cronExpression() {
        return "0 " + time.getMinute() + " " + time.getHour() + " * * *";
    }

    ZoneId zone() {
        return zone;
    }

    ThreadPoolTaskScheduler taskScheduler() {
        return taskScheduler;
    }
}
