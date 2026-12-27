package org.example.streaming.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import reactor.core.Exceptions;

/**
 * What one subscription with a filter was sent, so that a row which stops matching leaves it and nothing
 * is said about a row it never held (SPEC-0169).
 *
 * <p>Each live event is decided on when it arrives ({@link #arrived}), so only what the subscriber will get
 * waits for it. While the snapshot is read it is not yet known which rows are sent: the newest change of each
 * row is held until {@link #endSnapshot}.
 *
 * <p>The version of a row that left is kept, so that an older one does not bring it back. Shown rows and rows
 * that left are bounded separately, the ones used longest ago forgotten first: however many rows pass through
 * the filter, a quiet one that is still shown is remembered. A version of null cannot be compared and counts
 * as new.
 *
 * <p>Synchronized, because the Kafka thread and the thread that reads the snapshot both use it.
 */
class FilteredRows<E> {

    /** The newest change of a row while the snapshot is read; {@code event} is what the subscriber would get for it. */
    private record Held<E>(Long version, boolean matching, E event) {
    }

    private final Function<E, String> key;
    private final Function<E, Long> version;
    private final Predicate<E> matches;
    private final UnaryOperator<E> leave;
    private final int maxRows;
    private final int maxHeld;

    /** The version of each row the subscriber holds, and of each row that left it. */
    private final Map<String, Long> shown;
    private final Map<String, Long> left;

    private final Map<String, Held<E>> held = new LinkedHashMap<>();
    private int heldMatching;
    private boolean snapshotEnded;

    /**
     * @param leave   makes the event that takes a row away out of the change that made it leave
     * @param maxRows the most rows remembered as shown, and the most as left
     * @param maxHeld the most matching rows held while the snapshot is read
     */
    FilteredRows(Function<E, String> key, Function<E, Long> version, Predicate<E> matches,
            UnaryOperator<E> leave, int maxRows, int maxHeld) {
        this.key = key;
        this.version = version;
        this.matches = matches;
        this.leave = leave;
        this.maxRows = maxRows;
        this.maxHeld = maxHeld;
        this.shown = bounded(maxRows);
        this.left = bounded(maxRows);
    }

    synchronized void sentInSnapshot(E row) {
        shown.put(key.apply(row), version.apply(row));
    }

    /**
     * The snapshot has been sent, or there is none: what the subscriber gets for the changes held meanwhile.
     * From now on {@link #arrived} answers at once.
     */
    synchronized List<E> endSnapshot() {
        snapshotEnded = true;
        List<E> changes = held.entrySet().stream()
                .filter(change -> isSent(change.getKey(), change.getValue().version(), change.getValue().matching()))
                .map(change -> change.getValue().event())
                .toList();
        held.clear();
        return changes;
    }

    /**
     * What the subscriber gets for a live event: the event, the leave event of its row, or null.
     *
     * @throws RuntimeException an overflow ({@link Exceptions#isOverflow}) when too many rows changed while the
     *         snapshot is read
     */
    synchronized E arrived(E event) {
        String id = key.apply(event);
        Long changed = version.apply(event);
        boolean matching = matches.test(event);
        if (!snapshotEnded) {
            hold(id, new Held<>(changed, matching, matching ? event : leave.apply(event)));
            return null;
        }
        if (!isSent(id, changed, matching)) {
            return null;
        }
        return matching ? event : leave.apply(event);
    }

    private void hold(String id, Held<E> change) {
        Held<E> earlier = held.get(id);
        if (earlier != null) {
            if (!isNewer(change.version(), earlier.version())) {
                return;
            }
            held.remove(id);
            heldMatching -= earlier.matching() ? 1 : 0;
        }
        held.put(id, change);
        heldMatching += change.matching() ? 1 : 0;
        if (heldMatching > maxHeld || held.size() > maxRows) {
            throw Exceptions.failWithOverflow("Too many rows changed while the snapshot was read");
        }
    }

    /** Whether the subscriber gets this change, as a row or as its leave event; the row is then up to date. */
    private boolean isSent(String id, Long changed, boolean matching) {
        boolean isShown = shown.containsKey(id);
        if (!matching && !isShown && !left.containsKey(id)) {
            return false; // a row it never held
        }
        Long known = isShown ? shown.get(id) : left.get(id);
        if (!isNewer(changed, known)) {
            return false;
        }
        Long latest = changed != null ? changed : known;
        (matching ? left : shown).remove(id);
        (matching ? shown : left).put(id, latest);
        return matching || isShown;
    }

    private static boolean isNewer(Long version, Long known) {
        return version == null || known == null || version > known;
    }

    private static Map<String, Long> bounded(int maxRows) {
        return new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                return size() > maxRows;
            }
        };
    }
}
