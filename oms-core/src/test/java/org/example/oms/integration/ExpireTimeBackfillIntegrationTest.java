package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.Side;
import org.example.common.model.cmd.TimeInForce;
import org.example.oms.service.command.OrderCreateCommandProcessor;
import org.example.oms.service.endofday.ExpireTimeBackfill;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0089 AC-8: orders persisted before every order carried an expireTime get one at start-up,
 * by the same rule as new orders, from the time they were received. Such orders are simulated by
 * clearing expire_time (and setting the time in force and received time) on created orders.
 */
class ExpireTimeBackfillIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");

    @Autowired ExpireTimeBackfill backfill;
    @Autowired OrderCreateCommandProcessor orderCreateCommandProcessor;
    @Autowired JdbcTemplate jdbc;

    private static Instant ny(String localDateTime) {
        return LocalDateTime.parse(localDateTime).atZone(NY).toInstant();
    }

    /** An order as stored before SPEC-0089: this time in force, received then, no expire time. */
    private String legacy(String timeInForce, Instant receivedTime) {
        var order = new org.example.common.model.cmd.Order()
                .clOrdId("CL-" + UUID.randomUUID()).sessionId("SES-BF").account("ACC-BF").symbol("AAPL")
                .side(Side.BUY).ordType(OrdType.LIMIT).price(new BigDecimal("170")).orderQty(new BigDecimal("100"))
                .timeInForce(TimeInForce.DAY);
        var result = orderCreateCommandProcessor.process(new OrderCreateCmd().type("OrderCreateCmd").order(order), Instant.now());
        assertTrue(result.isSuccess(), result.getErrorMessage());
        jdbc.update("update orders set expire_time = null, time_in_force = ?, order_received_time = ? where order_id = ?",
                timeInForce, Timestamp.from(receivedTime), result.getOrderId());
        return result.getOrderId();
    }

    private Instant expireTime(String orderId) {
        Timestamp value = jdbc.queryForObject("select expire_time from orders where order_id = ?", Timestamp.class, orderId);
        return value == null ? null : value.toInstant();
    }

    @Test
    void backfillsNullExpireTimeByRule() {
        String day = legacy("DAY", ny("2026-11-30T10:00"));
        String noTif = legacy(null, ny("2026-11-30T18:00"));
        String gtc = legacy("GOOD_TILL_CANCEL", ny("2026-11-30T10:00"));
        // A GTD order without an expiry behaved as GTC; it gets the GTC rule.
        String gtd = legacy("GOOD_TILL_DATE", ny("2026-11-30T10:00"));

        assertTrue(backfill.backfill() >= 4);

        assertEquals(ny("2026-11-30T17:00"), expireTime(day));
        assertEquals(ny("2026-12-01T17:00"), expireTime(noTif));
        assertEquals(ny("2027-11-30T17:00"), expireTime(gtc));
        assertEquals(ny("2027-11-30T17:00"), expireTime(gtd));
        assertEquals(0, jdbc.queryForObject(
                "select count(*) from orders where state in ('LIVE', 'UNACK') and expire_time is null", Integer.class));
    }

    @Test
    void backfillIsIdempotent() {
        String day = legacy("DAY", ny("2026-11-30T10:00"));
        backfill.backfill();
        Instant first = expireTime(day);
        Long version = jdbc.queryForObject("select tx_nr from orders where order_id = ?", Long.class, day);

        assertEquals(0, backfill.backfill(), "nothing left to fill in");

        assertEquals(first, expireTime(day));
        assertEquals(version, jdbc.queryForObject("select tx_nr from orders where order_id = ?", Long.class, day),
                "the order's version is not touched");
    }
}
