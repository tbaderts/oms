package org.example.oms.service.command;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.example.oms.service.leadership.Leadership;
import org.example.oms.service.leadership.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * The order trees held behind a dead-lettered command (SPEC-0149): the only code that reads or writes
 * {@code held_command_keys}.
 *
 * <p>A dead-lettered command record has one row, under its position in the command topic, its key and
 * the root of the order tree the key names. While a tree has a row, its commands are not applied, so
 * none of them runs ahead of the dead-lettered one. The row goes when its dead letter has been redriven
 * and handled. A record that names no known order holds its key only.
 *
 * <p>The table is read for every command, on the command's own connection: every instance sees a hold
 * as soon as it is committed. It is empty almost always.
 *
 * <p>The gauge {@value #HELD_KEYS} is read as the orders by state are: at most once per
 * {@code refresh} and by the scheduler leader. An instance that has just written or released a hold
 * reads it too, and reports it until the next refresh is due. Otherwise it reports no value.
 */
@Slf4j
@Component
public class HeldKeys {

    /** Order trees (or keys that name no order) held behind a dead-lettered command. */
    public static final String HELD_KEYS = "oms.commands.held_keys";

    /** On a dead letter: the dead-lettered command this one was held behind. */
    public static final String HELD_BEHIND_HEADER = "dlt-held-behind";

    /**
     * On a redriven command: the hold it is the answer to. Reserved for the redrive: a record that
     * carries it is applied although its tree is held.
     */
    public static final String REDRIVE_HOLD_HEADER = "oms-redrive-hold";

    /** The width of the text columns. A longer key names no order. */
    private static final int MAX_LENGTH = 255;

    /**
     * Records delivered again although they hold their key: their dead letter may never have been written.
     * One entry per such record between its check and its end, on the instance that consumes it.
     */
    private final Set<RecordPosition> redelivered = ConcurrentHashMap.newKeySet();

    private final JdbcTemplate jdbc;
    private final Leadership leadership;
    private final Clock clock;
    private final Duration refresh;

    /** The last count read, NaN for none, and when. Guarded by {@code this}. */
    private double held = Double.NaN;
    private Instant readAt;

    public HeldKeys(JdbcTemplate jdbc, MeterRegistry meterRegistry, Leadership leadership, Clock clock,
            @Value("${oms.commands.held-keys.refresh:15s}") Duration refresh) {
        this.jdbc = jdbc;
        this.leadership = leadership;
        this.clock = clock;
        this.refresh = refresh;
        Gauge.builder(HELD_KEYS, this, HeldKeys::heldTrees)
                .description("Order trees held behind a dead-lettered command")
                .strongReference(true)
                .register(meterRegistry);
    }

    /** An earlier dead letter of the same tree, and whether it is on its way back already. */
    public record EarlierHold(RecordPosition position, boolean redriven) {}

    /**
     * Holds the record's key and the tree it names. The same record holds once, however often it is dead-lettered.
     *
     * @param inPlaceOf the hold this record was the redrive of, whose place among the tree's holds it
     *     takes; null for a place at the end
     */
    public void hold(RecordPosition record, String key, String cause, RecordPosition inPlaceOf) {
        redelivered.remove(record);
        RecordPosition place = inPlaceOf != null ? inPlaceOf : record;
        // max(): order_id has no unique constraint, and a second row must not fail the hold.
        jdbc.update("""
                INSERT INTO held_command_keys
                    (topic, record_partition, record_offset, record_key, root_order_id, cause, held_at)
                VALUES (?, ?, ?, ?,
                    (SELECT max(coalesce(o.root_order_id, o.order_id)) FROM orders o WHERE o.order_id = ?), ?,
                    coalesce((SELECT p.held_at FROM held_command_keys p
                              WHERE p.topic = ? AND p.record_partition = ? AND p.record_offset = ?), now()))
                ON CONFLICT DO NOTHING
                """, record.topic(), record.partition(), record.offset(), cut(key), cut(key), cut(cause),
                place.topic(), place.partition(), place.offset());
        read();
    }

    /**
     * The earliest dead-lettered command this one must wait for: of the order's tree, or of the key its
     * record was sent with. A record does not wait for itself or for one dead-lettered after it from its
     * partition, so a redelivered dead letter is handled as it was the first time. A redriven one waits for
     * nothing.
     */
    public Optional<RecordPosition> heldBehind(String orderId, CommandOrigin origin) {
        CommandOrigin.KafkaRecord from = origin.kafkaRecord();
        if (from != null && from.redriveOf() != null) {
            return Optional.empty();
        }
        String key = from != null ? from.key() : null;
        if (orderId == null && key == null) {
            return Optional.empty();
        }
        String held = """
                SELECT h.topic, h.record_partition, h.record_offset FROM held_command_keys h
                WHERE (h.record_key IN (?, ?)
                       OR h.root_order_id IN (SELECT coalesce(o.root_order_id, o.order_id) FROM orders o WHERE o.order_id = ?))
                """;
        String order = " ORDER BY h.held_at, h.record_offset LIMIT 1";
        if (from == null) {
            return first(jdbc.query(held + order, HeldKeys::position, cut(orderId), cut(key), cut(orderId)));
        }
        RecordPosition own = from.position();
        // Its own row comes last: it is the answer only when nothing else holds the record. A later record
        // of the partition can hold an earlier place, as a redrive that failed again: that one is waited for.
        List<RecordPosition> behind = jdbc.query(held + """
                 AND NOT (h.topic = ? AND h.record_partition = ? AND h.record_offset > ?
                         AND h.held_at >= coalesce((SELECT own.held_at FROM held_command_keys own
                             WHERE own.topic = ? AND own.record_partition = ? AND own.record_offset = ?), '-infinity'))
                ORDER BY (h.topic = ? AND h.record_partition = ? AND h.record_offset = ?), h.held_at, h.record_offset
                LIMIT 1
                """,
                HeldKeys::position, cut(orderId), cut(key), cut(orderId),
                own.topic(), own.partition(), own.offset(),
                own.topic(), own.partition(), own.offset(),
                own.topic(), own.partition(), own.offset());
        if (behind.equals(List.of(own))) {
            redelivered.add(own);
            return Optional.empty();
        }
        return first(behind);
    }

    /**
     * A record was handled: applied, or refused and acknowledged. Releases the hold it was the redrive of,
     * and its own when it was delivered again after its dead letter could not be written: nobody could
     * redrive that one.
     */
    public void handled(CommandOrigin.KafkaRecord record) {
        if (record.redriveOf() != null) {
            release(record.redriveOf());
            release(record.position());
        } else if (redelivered.contains(record.position())) {
            release(record.position());
            redelivered.remove(record.position());
        }
    }

    /** Removes a hold whose dead letter has been dealt with. Does nothing when it is gone. */
    public void release(RecordPosition record) {
        jdbc.update("DELETE FROM held_command_keys WHERE topic = ? AND record_partition = ? AND record_offset = ?",
                record.topic(), record.partition(), record.offset());
        read();
    }

    /** Whether this record holds its key. */
    public boolean isHeld(RecordPosition record) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM held_command_keys
                               WHERE topic = ? AND record_partition = ? AND record_offset = ?)
                """, Boolean.class, record.topic(), record.partition(), record.offset()));
    }

    /** Notes that the held record was written back to the command topic. */
    public void markRedriven(RecordPosition record) {
        jdbc.update("""
                UPDATE held_command_keys SET redriven_at = now()
                WHERE topic = ? AND record_partition = ? AND record_offset = ?
                """, record.topic(), record.partition(), record.offset());
    }

    /** The earliest hold of the record's tree that is older than the record's own. */
    public Optional<EarlierHold> earlierHold(RecordPosition record) {
        return first(jdbc.query("""
                SELECT e.topic, e.record_partition, e.record_offset, e.redriven_at
                FROM held_command_keys own
                JOIN held_command_keys e ON (e.record_key = own.record_key OR e.root_order_id = own.root_order_id)
                    AND (e.held_at, e.record_offset, e.record_partition)
                        < (own.held_at, own.record_offset, own.record_partition)
                WHERE own.topic = ? AND own.record_partition = ? AND own.record_offset = ?
                ORDER BY e.held_at, e.record_offset LIMIT 1
                """, (row, n) -> new EarlierHold(position(row, n), row.getObject("redriven_at") != null),
                record.topic(), record.partition(), record.offset()));
    }

    /** The gauge's value. */
    synchronized double heldTrees() {
        if (readAt == null || !clock.instant().isBefore(readAt.plus(refresh))) {
            // As the orders by state (SPEC-0139): a gauge neither takes the role nor asks for it.
            if (leadership.heldAtLastCheck(Role.SCHEDULER)) {
                read();
            } else {
                held = Double.NaN;
            }
        }
        return held;
    }

    /** Counts the held trees for the gauge. A count that fails is no reason to fail the command it follows. */
    private synchronized void read() {
        readAt = clock.instant();
        try {
            Long trees = jdbc.queryForObject(
                    "SELECT count(DISTINCT coalesce(root_order_id, record_key)) FROM held_command_keys", Long.class);
            held = trees != null ? trees : Double.NaN;
        } catch (RuntimeException e) {
            log.warn("Held keys could not be counted; reporting no value until the next refresh in {}", refresh, e);
            held = Double.NaN;
        }
    }

    private static RecordPosition position(ResultSet row, int n) throws SQLException {
        return new RecordPosition(row.getString("topic"), row.getInt("record_partition"), row.getLong("record_offset"));
    }

    private static <T> Optional<T> first(List<T> rows) {
        return rows.stream().findFirst();
    }

    /** As the column takes it: a key is whatever a sender wrote, and PostgreSQL stores no NUL character. */
    private static String cut(String text) {
        if (text == null) {
            return null;
        }
        String storable = text.replace('\0', '\uFFFD');
        return storable.length() > MAX_LENGTH ? storable.substring(0, MAX_LENGTH) : storable;
    }
}
