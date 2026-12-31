package org.omslab.core.service.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.omslab.core.integration.AbstractKafkaPostgresIntegrationTest;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.leadership.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0149 AC-1, AC-9: the table of holds, on PostgreSQL. */
class HeldKeysTest extends AbstractKafkaPostgresIntegrationTest {

    private static final String TOPIC = "held-keys-test";
    private static final Instant NOW = Instant.parse("2026-12-25T10:00:00Z");

    @Autowired HeldKeys heldKeys;
    @Autowired JdbcTemplate jdbc;

    private String root;
    private String child;

    @BeforeEach
    void anOrderTree() {
        jdbc.update("delete from held_command_keys where topic = ?", TOPIC);
        root = "HK-" + UUID.randomUUID();
        child = root + "-C";
        order(root, null);
        order(child, root);
    }

    @AfterEach
    void removeWhatTheTestWrote() {
        jdbc.update("delete from held_command_keys where topic = ?", TOPIC);
        jdbc.update("delete from orders where order_id in (?, ?)", root, child);
    }

    @Test
    void holdingTheSameRecordTwiceKeepsOneRow() {
        heldKeys.hold(at(0, 5), root, "Boom", null);
        heldKeys.hold(at(0, 5), root, "Boom", null);

        assertThat(jdbc.queryForList("select record_key, root_order_id, cause from held_command_keys where topic = ?", TOPIC))
                .singleElement().satisfies(row -> assertThat(row)
                        .containsEntry("record_key", root).containsEntry("root_order_id", root).containsEntry("cause", "Boom"));
    }

    @Test
    void aHoldOnAChildCoversItsTree() {
        heldKeys.hold(at(0, 5), child, "Boom", null);

        assertThat(heldKeys.heldBehind(child, rest())).contains(at(0, 5));
        assertThat(heldKeys.heldBehind(root, rest())).as("its parent").contains(at(0, 5));
        assertThat(heldKeys.heldBehind("HK-" + UUID.randomUUID(), rest())).as("another order").isEmpty();
    }

    @Test
    void aKeyThatNamesNoOrderHoldsItself() {
        String key = "HK-" + UUID.randomUUID();
        heldKeys.hold(at(0, 5), key, "Boom", null);

        assertThat(heldKeys.heldBehind(null, kafka(at(0, 6), key))).as("a create sent with the key").contains(at(0, 5));
        assertThat(heldKeys.heldBehind(key, rest())).contains(at(0, 5));
        assertThat(heldKeys.heldBehind(null, kafka(at(0, 7), null))).as("a record without a key").isEmpty();
        assertThat(heldKeys.heldBehind(null, rest())).isEmpty();
    }

    @Test
    void theEarliestHoldIsNamed() {
        heldKeys.hold(at(1, 90), root, "First", null);
        heldKeys.hold(at(0, 5), child, "Second", null);

        assertThat(heldKeys.heldBehind(root, rest())).contains(at(1, 90));
        assertThat(heldKeys.earlierHold(at(0, 5))).contains(new HeldKeys.EarlierHold(at(1, 90), false));
        assertThat(heldKeys.earlierHold(at(1, 90))).isEmpty();

        heldKeys.markRedriven(at(1, 90));

        assertThat(heldKeys.earlierHold(at(0, 5))).as("still there until it was handled")
                .contains(new HeldKeys.EarlierHold(at(1, 90), true));
        heldKeys.release(at(1, 90));
        assertThat(heldKeys.earlierHold(at(0, 5))).isEmpty();
        assertThat(heldKeys.heldBehind(root, rest())).contains(at(0, 5));
    }

    /** AC-9: a redelivered dead letter is handled as it was the first time. */
    @Test
    void aRecordIsNotHeldByItselfOrALaterOneOfItsPartition() {
        heldKeys.hold(at(0, 5), root, "Boom", null);
        heldKeys.hold(at(0, 6), root, "KeyHeldException", null);

        assertThat(heldKeys.heldBehind(root, kafka(at(0, 5), root))).isEmpty();
        assertThat(heldKeys.heldBehind(root, kafka(at(0, 6), root))).contains(at(0, 5));
        assertThat(heldKeys.heldBehind(root, kafka(at(1, 2), root))).as("another partition").contains(at(0, 5));
    }

    @Test
    void aRedrivenRecordWaitsForNothing() {
        heldKeys.hold(at(0, 5), root, "Boom", null);
        var redriven = CommandOrigin.kafka("p", NOW, new CommandOrigin.KafkaRecord(at(0, 9), root, at(0, 5)));

        assertThat(heldKeys.heldBehind(root, redriven)).isEmpty();
    }

    @Test
    void releasingWhatIsNotHeldDoesNothing() {
        heldKeys.hold(at(0, 5), root, "Boom", null);

        assertThatCode(() -> heldKeys.release(at(0, 99))).doesNotThrowAnyException();
        assertThat(heldKeys.isHeld(at(0, 5))).isTrue();
        heldKeys.release(at(0, 5));
        assertThat(heldKeys.isHeld(at(0, 5))).isFalse();
        assertThat(heldKeys.heldBehind(root, rest())).isEmpty();
    }

    /** Handling a record releases its own hold only when the check saw it delivered again with one. */
    @Test
    void aHandledRecordReleasesWhatItHeld() {
        var origin = kafka(at(0, 5), root);
        assertThat(heldKeys.heldBehind(root, origin)).isEmpty();
        heldKeys.hold(at(0, 5), root, "Boom", null);

        assertThat(heldKeys.heldBehind(root, origin)).as("delivered again").isEmpty();
        heldKeys.handled(origin.kafkaRecord());
        assertThat(heldKeys.isHeld(at(0, 5))).isFalse();

        heldKeys.hold(at(0, 9), root, "Boom", null);
        heldKeys.hold(at(0, 3), root, "Boom", null);
        heldKeys.handled(new CommandOrigin.KafkaRecord(at(0, 9), root, at(0, 3)));
        assertThat(heldKeys.heldBehind(root, rest())).as("a redrive, its own and the one it answers").isEmpty();
    }

    /** A redrive that failed again is later in the partition and first in the tree. */
    @Test
    void aHoldInPlaceOfAnotherKeepsItsPlace() {
        heldKeys.hold(at(0, 5), root, "Boom", null);
        heldKeys.hold(at(0, 6), root, "KeyHeldException", null);

        heldKeys.hold(at(0, 20), root, "Boom", at(0, 5));
        heldKeys.release(at(0, 5));

        assertThat(heldKeys.heldBehind(root, rest())).contains(at(0, 20));
        assertThat(heldKeys.earlierHold(at(0, 6))).contains(new HeldKeys.EarlierHold(at(0, 20), false));
        assertThat(heldKeys.earlierHold(at(0, 20))).isEmpty();
        assertThat(heldKeys.heldBehind(root, kafka(at(0, 6), root))).as("the next one, delivered again").contains(at(0, 20));
    }

    /** What PostgreSQL cannot store must not keep the record from being dead-lettered. */
    @Test
    void aKeyWithANulCharacterHolds() {
        String key = "HK-\0-" + UUID.randomUUID();

        heldKeys.hold(at(0, 5), key, "Boom", null);

        assertThat(heldKeys.heldBehind(null, kafka(at(0, 6), key))).contains(at(0, 5));
    }

    @Test
    void aLongKeyIsCut() {
        String key = "HK-" + UUID.randomUUID() + "x".repeat(400);

        heldKeys.hold(at(0, 5), key, "B".repeat(400), null);

        assertThat(heldKeys.heldBehind(null, kafka(at(0, 6), key))).contains(at(0, 5));
    }

    /** The gauge counts trees; a follower reports what it just changed, and no value after the refresh. */
    @Test
    void theGaugeCountsTreesAndOnlyTheLeaderKeepsReporting() {
        jdbc.update("delete from held_command_keys");
        MovableClock clock = new MovableClock();
        Leadership leadership = mock(Leadership.class);
        HeldKeys own = new HeldKeys(jdbc, new SimpleMeterRegistry(), leadership, clock, Duration.ofSeconds(15));
        assertThat(own.heldTrees()).as("a follower").isNaN();

        own.hold(at(0, 5), root, "Boom", null);
        own.hold(at(0, 6), child, "KeyHeldException", null);
        own.hold(at(0, 7), "HK-" + UUID.randomUUID(), "Boom", null);
        assertThat(own.heldTrees()).as("one tree and one key").isEqualTo(2.0);

        clock.now = NOW.plusSeconds(16);
        assertThat(own.heldTrees()).as("a follower, later").isNaN();

        when(leadership.heldAtLastCheck(Role.SCHEDULER)).thenReturn(true);
        clock.now = NOW.plusSeconds(32);
        assertThat(own.heldTrees()).as("the leader").isEqualTo(2.0);
        jdbc.update("delete from held_command_keys");
        assertThat(own.heldTrees()).as("not read again before the refresh").isEqualTo(2.0);
        clock.now = NOW.plusSeconds(48);
        assertThat(own.heldTrees()).isZero();
    }

    private static final class MovableClock extends Clock {
        private Instant now = NOW;

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static RecordPosition at(int partition, long offset) {
        return new RecordPosition(TOPIC, partition, offset);
    }

    private static CommandOrigin rest() {
        return CommandOrigin.rest("tester", NOW);
    }

    private static CommandOrigin kafka(RecordPosition position, String key) {
        return CommandOrigin.kafka("p", NOW, new CommandOrigin.KafkaRecord(position, key, null));
    }

    private void order(String orderId, String rootOrderId) {
        jdbc.update("insert into orders (id, order_id, root_order_id, version) values (nextval('order_seq'), ?, ?, 1)",
                orderId, rootOrderId);
    }
}
