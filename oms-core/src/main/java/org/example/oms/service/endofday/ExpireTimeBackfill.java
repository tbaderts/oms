package org.example.oms.service.endofday;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.example.common.model.TimeInForce;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Fills in {@code expireTime} on orders stored before every order carried one (SPEC-0089), at
 * start-up, by the same rule as a new order ({@link ExpireTimePolicy}) from the time it was received.
 * A GOOD_TILL_DATE order without one gets the GOOD_TILL_CANCEL rule, which is how it behaved.
 *
 * <p>Done here, not in a Liquibase changeset, so the rule exists once (design D3). Each row is
 * written only while it is still null, so the run is idempotent and safe on several instances. It
 * fills in a missing value rather than changing the order, so it appends no event and leaves the
 * order's version alone, as the 023 backfill did. Off with {@code oms.expiry.backfill-enabled=false},
 * as in the read-only query profile.
 */
@Component
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "oms.expiry", name = "backfill-enabled", havingValue = "true", matchIfMissing = true)
public class ExpireTimeBackfill implements ApplicationRunner {

    private static final int PAGE = 1_000;

    private final JdbcTemplate jdbc;
    private final ExpireTimePolicy expireTimePolicy;
    private final Clock clock;

    private record Row(long id, TimeInForce timeInForce, Instant receivedAt) {}

    @Override
    public void run(ApplicationArguments args) {
        try {
            backfill();
        } catch (RuntimeException e) {
            log.error("Backfill of expireTime failed; retried at the next start-up", e);
        }
    }

    /** Fills in every order without an expire time; returns how many were written. */
    public int backfill() {
        Instant now = clock.instant();
        int written = 0;
        long after = 0;
        while (true) {
            List<Row> rows = jdbc.query(
                    "select id, time_in_force, coalesce(order_received_time, sending_time, transact_time) as received_at "
                            + "from orders where expire_time is null and id > ? order by id limit ?",
                    (rs, n) -> {
                        String tif = rs.getString("time_in_force");
                        Timestamp received = rs.getTimestamp("received_at");
                        return new Row(rs.getLong("id"), tif == null ? null : TimeInForce.valueOf(tif),
                                received == null ? now : received.toInstant());
                    },
                    after, PAGE);
            if (rows.isEmpty()) {
                break;
            }
            for (Row row : rows) {
                Instant expireTime = expireTimePolicy.expireTimeFor(row.timeInForce(), null, row.receivedAt());
                written += jdbc.update("update orders set expire_time = ? where id = ? and expire_time is null",
                        Timestamp.from(expireTime), row.id());
            }
            after = rows.getLast().id();
        }
        if (written > 0) {
            log.info("Backfilled expireTime on {} order(s)", written);
        }
        return written;
    }
}
