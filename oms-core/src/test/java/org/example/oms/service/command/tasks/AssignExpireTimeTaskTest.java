package org.example.oms.service.command.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.example.common.model.Order;
import org.example.common.model.TimeInForce;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.endofday.ExpireTimePolicy;
import org.junit.jupiter.api.Test;

/** SPEC-0089 AC-1 to AC-4: the create pipeline sets every order's expireTime. */
class AssignExpireTimeTaskTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final Instant RECEIVED = ny("2026-12-02T10:00");
    private static final Instant CLOCK = ny("2026-12-02T18:00");

    private final AssignExpireTimeTask task = new AssignExpireTimeTask(
            new ExpireTimePolicy("17:00", NY, 365), Clock.fixed(CLOCK, ZoneOffset.UTC));

    private static Instant ny(String localDateTime) {
        return LocalDateTime.parse(localDateTime).atZone(NY).toInstant();
    }

    private Order run(TimeInForce tif, Instant clientExpireTime, Instant receivedTime) {
        OrderTaskContext context = new OrderTaskContext(
                Order.builder().timeInForce(tif).expireTime(clientExpireTime).build());
        context.setReceivedTime(receivedTime);
        assertEquals(TaskResult.Status.SUCCESS, task.execute(context).getStatus());
        return context.getOrder();
    }

    // AC-1: from the boundary time
    @Test
    void dayOrderGetsTheCutoffAfterItsReceivedTime() {
        assertEquals(ny("2026-12-02T17:00"), run(TimeInForce.DAY, null, RECEIVED).getExpireTime());
    }

    // AC-1: no boundary time recorded → the clock
    @Test
    void withoutReceivedTimeTheClockIsUsed() {
        assertEquals(ny("2026-12-03T17:00"), run(TimeInForce.DAY, null, null).getExpireTime());
    }

    // AC-3
    @Test
    void gtcOrderGetsItsMaximumLifetime() {
        assertEquals(ny("2027-12-02T17:00"), run(TimeInForce.GOOD_TILL_CANCEL, null, RECEIVED).getExpireTime());
    }

    // AC-4
    @Test
    void gtdKeepsClientExpireTime() {
        Instant client = ny("2026-12-10T12:00");
        assertEquals(client, run(TimeInForce.GOOD_TILL_DATE, client, RECEIVED).getExpireTime());
    }

    // AC-4
    @Test
    void nonGtdReplacesClientExpireTime() {
        assertEquals(ny("2026-12-02T17:00"),
                run(TimeInForce.DAY, ny("2026-12-10T12:00"), RECEIVED).getExpireTime());
    }
}
