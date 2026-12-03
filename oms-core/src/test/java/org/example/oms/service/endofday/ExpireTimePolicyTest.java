package org.example.oms.service.endofday;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import org.example.common.model.TimeInForce;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** SPEC-0089 AC-1 to AC-3: the expire time of an order from its time in force. */
class ExpireTimePolicyTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private final ExpireTimePolicy policy = new ExpireTimePolicy("17:00", NY, 365);

    private static Instant ny(String localDateTime) {
        return LocalDateTime.parse(localDateTime).atZone(NY).toInstant();
    }

    // AC-1
    @Test
    void dayOrderBeforeCutoffExpiresAtTodaysCutoff() {
        assertEquals(ny("2026-12-02T17:00"), policy.expireTimeFor(TimeInForce.DAY, null, ny("2026-12-02T10:00")));
    }

    // AC-1
    @Test
    void dayOrderAfterCutoffExpiresAtTomorrowsCutoff() {
        assertEquals(ny("2026-12-03T17:00"), policy.expireTimeFor(TimeInForce.DAY, null, ny("2026-12-02T17:30")));
    }

    // AC-1: at the cutoff exactly is still that cutoff ("at or after").
    @Test
    void dayOrderAtCutoffExpiresAtThatCutoff() {
        assertEquals(ny("2026-12-02T17:00"), policy.expireTimeFor(TimeInForce.DAY, null, ny("2026-12-02T17:00")));
    }

    // AC-1: FIX tag 59 defaults to DAY.
    @Test
    void noTimeInForceIsDay() {
        assertEquals(ny("2026-12-02T17:00"), policy.expireTimeFor(null, null, ny("2026-12-02T10:00")));
    }

    // AC-1: the cutoff is a wall-clock time in the zone, on either side of a DST change.
    @Test
    void cutoffFollowsZoneAcrossDst() {
        assertEquals(Instant.parse("2026-03-06T22:00:00Z"),
                policy.expireTimeFor(TimeInForce.DAY, null, ny("2026-03-06T10:00")));
        assertEquals(Instant.parse("2026-03-09T21:00:00Z"),
                policy.expireTimeFor(TimeInForce.DAY, null, ny("2026-03-09T10:00")));
    }

    // AC-2
    @ParameterizedTest
    @EnumSource(value = TimeInForce.class,
            names = {"IMMEDIATE_OR_CANCEL", "FILL_OR_KILL", "AT_THE_OPENING", "AT_THE_CLOSE", "GOOD_TILL_CROSSING"})
    void sessionBoundTimesInForceExpireAtNextCutoff(TimeInForce tif) {
        assertEquals(ny("2026-12-02T17:00"), policy.expireTimeFor(tif, null, ny("2026-12-02T10:00")));
    }

    // AC-3
    @Test
    void gtcExpiresAfterMaxDaysAtCutoff() {
        assertEquals(ny("2027-12-02T17:00"),
                policy.expireTimeFor(TimeInForce.GOOD_TILL_CANCEL, null, ny("2026-12-02T10:00")));
        // received after the cutoff: still day D + 365, the received calendar day
        assertEquals(ny("2027-12-02T17:00"),
                policy.expireTimeFor(TimeInForce.GOOD_TILL_CANCEL, null, ny("2026-12-02T18:00")));
    }

    // AC-3
    @Test
    void gtcMaxDaysMustBePositive() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new ExpireTimePolicy("17:00", NY, 0));
        assertEquals(true, e.getMessage().contains("oms.expiry.gtc-max-days"));
    }

    // AC-4: GTD keeps the client's value; other times in force ignore it.
    @Test
    void gtdKeepsClientExpireTimeOthersIgnoreIt() {
        Instant client = ny("2026-12-10T12:00");
        assertEquals(client, policy.expireTimeFor(TimeInForce.GOOD_TILL_DATE, client, ny("2026-12-02T10:00")));
        assertEquals(ny("2026-12-02T17:00"), policy.expireTimeFor(TimeInForce.DAY, client, ny("2026-12-02T10:00")));
    }

    // AC-8: a legacy GTD order without an expiry gets the GTC rule (it behaved as GTC).
    @Test
    void gtdWithoutClientExpireTimeFallsBackToGtcRule() {
        assertEquals(ny("2027-12-02T17:00"),
                policy.expireTimeFor(TimeInForce.GOOD_TILL_DATE, null, ny("2026-12-02T10:00")));
    }

    @Test
    void badTimeIsRefusedWithThePropertyName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new ExpireTimePolicy("5pm", NY, 365));
        assertEquals(true, e.getMessage().contains("oms.end-of-day.time"));
    }
}
