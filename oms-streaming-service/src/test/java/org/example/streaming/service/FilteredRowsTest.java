package org.example.streaming.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.Test;

import reactor.core.Exceptions;

/** SPEC-0169: what a filtered subscription was sent, and what leaves it. */
class FilteredRowsTest {

    /** A change of a row: a stand-in for an order or a fill event. */
    private record Change(String id, Long version, boolean matching, boolean leave) {
    }

    private static Change matching(String id, Long version) {
        return new Change(id, version, true, false);
    }

    private static Change other(String id, Long version) {
        return new Change(id, version, false, false);
    }

    private static Change leave(String id, Long version) {
        return new Change(id, version, false, true);
    }

    private static FilteredRows<Change> rows(int maxRows, int maxHeld) {
        return new FilteredRows<>(Change::id, Change::version, Change::matching,
                change -> leave(change.id(), change.version()), maxRows, maxHeld);
    }

    /** A subscription that was sent A at version 3 in its snapshot, which has ended. */
    private static FilteredRows<Change> sentAAt3() {
        FilteredRows<Change> rows = rows(10, 10);
        rows.sentInSnapshot(matching("A", 3L));
        assertThat(rows.endSnapshot()).isEmpty();
        return rows;
    }

    @Test
    void aNewerMatchingChangeIsSentAndAnOlderOneIsNot() {
        FilteredRows<Change> rows = sentAAt3();

        assertThat(rows.arrived(matching("A", 2L))).isNull();
        assertThat(rows.arrived(matching("A", 3L))).isNull();
        assertThat(rows.arrived(matching("A", 4L))).isEqualTo(matching("A", 4L));
        assertThat(rows.arrived(matching("A", 4L))).as("repeated").isNull();
        assertThat(rows.arrived(matching("B", 1L))).as("another row").isEqualTo(matching("B", 1L));
    }

    @Test
    void aShownRowLeavesOnce() {
        FilteredRows<Change> rows = sentAAt3();

        assertThat(rows.arrived(other("A", 3L))).as("not newer").isNull();
        assertThat(rows.arrived(other("A", 4L))).isEqualTo(leave("A", 4L));
        assertThat(rows.arrived(other("A", 5L))).as("already gone").isNull();
        assertThat(rows.arrived(matching("A", 5L))).as("older than what is known").isNull();
        assertThat(rows.arrived(matching("A", 6L))).as("back").isEqualTo(matching("A", 6L));
        assertThat(rows.arrived(other("A", 7L))).as("leaves again").isEqualTo(leave("A", 7L));
    }

    @Test
    void nothingIsSentAboutARowNeverSent() {
        FilteredRows<Change> rows = sentAAt3();

        assertThat(rows.arrived(other("B", 1L))).isNull();
    }

    @Test
    void aChangeWithoutAVersionIsTakenAsNew() {
        FilteredRows<Change> rows = sentAAt3();

        assertThat(rows.arrived(matching("A", null))).isEqualTo(matching("A", null));
        assertThat(rows.arrived(matching("A", 3L))).as("the known version is kept").isNull();
        assertThat(rows.arrived(other("A", null))).isEqualTo(leave("A", null));
    }

    @Test
    void whatLeftDuringTheReadLeavesAtItsEnd() {
        FilteredRows<Change> rows = rows(10, 10);
        rows.sentInSnapshot(matching("A", 3L));
        rows.sentInSnapshot(matching("B", 3L));

        assertThat(rows.arrived(other("A", 5L))).isNull();
        assertThat(rows.arrived(matching("A", 4L))).as("late").isNull();
        assertThat(rows.arrived(other("B", 3L))).as("already in the snapshot").isNull();
        assertThat(rows.arrived(other("D", 3L))).as("never sent").isNull();

        assertThat(rows.endSnapshot()).containsExactly(leave("A", 5L));
        assertThat(rows.arrived(matching("A", 4L))).as("older than the leave").isNull();
        assertThat(rows.arrived(other("D", 4L))).as("still unknown").isNull();
    }

    /** Of a row that changes several times during the read, the newest change decides. */
    @Test
    void theNewestChangeDuringTheReadDecides() {
        FilteredRows<Change> rows = rows(10, 10);
        rows.arrived(other("A", 4L));
        rows.arrived(matching("A", 5L)); // left and came back
        rows.arrived(matching("B", 4L));
        rows.arrived(other("B", 5L)); // changed, then left
        rows.arrived(matching("C", 1L));
        rows.arrived(other("C", 2L)); // came and went, never sent
        rows.arrived(matching("D", 1L)); // new
        rows.sentInSnapshot(matching("A", 3L));
        rows.sentInSnapshot(matching("B", 3L));

        assertThat(rows.endSnapshot()).containsExactly(matching("A", 5L), leave("B", 5L), matching("D", 1L));
        assertThat(rows.arrived(other("A", 6L))).isEqualTo(leave("A", 6L));
    }

    /** Changes held during the read are bounded: past it the subscription ends rather than miss one (SPEC-0092 AC-7). */
    @Test
    void tooManyRowsChangedDuringTheReadIsAnOverflow() {
        FilteredRows<Change> rows = rows(4, 2);
        rows.arrived(matching("A", 1L));
        rows.arrived(matching("A", 2L));
        rows.arrived(matching("B", 1L));
        rows.arrived(other("C", 1L));
        rows.arrived(other("D", 1L));

        assertThatThrownBy(() -> rows.arrived(matching("C", 2L))).matches(Exceptions::isOverflow);

        FilteredRows<Change> small = rows(1, 10);
        small.arrived(other("A", 1L));
        assertThatThrownBy(() -> small.arrived(other("B", 1L))).matches(Exceptions::isOverflow);
    }

    /** Rows that left never push out one that is still shown, however many pass through the filter. */
    @Test
    void aShownRowIsNotForgottenForRowsThatLeft() {
        FilteredRows<Change> rows = rows(2, 10);
        rows.sentInSnapshot(matching("QUIET", 1L));
        rows.endSnapshot();

        for (int i = 0; i < 100; i++) {
            assertThat(rows.arrived(matching("O-" + i, 1L))).isNotNull();
            assertThat(rows.arrived(other("O-" + i, 2L))).isEqualTo(leave("O-" + i, 2L));
        }

        assertThat(rows.arrived(other("QUIET", 2L))).isEqualTo(leave("QUIET", 2L));
    }

    @Test
    void forgetsTheShownRowsUsedLongestAgo() {
        FilteredRows<Change> rows = rows(2, 10);
        rows.endSnapshot();
        rows.arrived(matching("A", 1L));
        rows.arrived(matching("B", 1L));
        rows.arrived(matching("A", 2L));

        rows.arrived(matching("C", 1L));

        assertThat(rows.arrived(other("A", 3L))).as("kept").isEqualTo(leave("A", 3L));
        assertThat(rows.arrived(other("B", 2L))).as("forgotten").isNull();
    }

    /** The end of the read and the row's change on two threads: the row leaves exactly once, either way. */
    @Test
    void aChangeThatCrossesTheEndOfTheReadIsNotLost() throws InterruptedException {
        for (int i = 0; i < 2_000; i++) {
            FilteredRows<Change> rows = rows(10, 10);
            rows.sentInSnapshot(matching("A", 3L));
            List<Change> live = new ArrayList<>();
            CountDownLatch start = new CountDownLatch(1);
            Thread kafka = Thread.ofVirtual().start(() -> {
                await(start);
                Change sent = rows.arrived(other("A", 4L));
                if (sent != null) {
                    live.add(sent);
                }
            });

            start.countDown();
            List<Change> sent = new ArrayList<>(rows.endSnapshot());
            kafka.join();
            sent.addAll(live);

            assertThat(sent).containsExactly(leave("A", 4L));
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
