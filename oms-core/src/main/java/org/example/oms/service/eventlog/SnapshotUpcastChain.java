package org.example.oms.service.eventlog;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import tools.jackson.databind.node.ObjectNode;

/**
 * The upcast steps of the stored order snapshot, from schema version 1 to {@code current}, one per
 * version (SPEC-0111).
 *
 * <p>The chain is validated when it is built: a step beyond {@code current}, two steps from the same
 * version, or a version below {@code current} without a step fails construction, so a broken chain
 * stops the application context from starting instead of failing on the first old row read.
 */
public final class SnapshotUpcastChain {

    private final int current;
    private final Map<Integer, SnapshotUpcastStep> steps;

    public SnapshotUpcastChain(List<? extends SnapshotUpcastStep> steps, int current) {
        if (current < 1) {
            throw new IllegalStateException("CURRENT event schema version must be at least 1, was " + current);
        }
        Map<Integer, SnapshotUpcastStep> byVersion = new TreeMap<>();
        for (SnapshotUpcastStep step : steps) {
            int from = step.fromVersion();
            if (from < 1 || from >= current) {
                throw new IllegalStateException("Upcast step v" + from + "→v" + (from + 1)
                        + " is beyond CURRENT " + current);
            }
            if (byVersion.putIfAbsent(from, step) != null) {
                throw new IllegalStateException("Two upcast steps from schema version " + from);
            }
        }
        for (int k = 1; k < current; k++) {
            if (!byVersion.containsKey(k)) {
                throw new IllegalStateException("No upcast step from schema version " + k + " to " + (k + 1)
                        + " (CURRENT is " + current + ")");
            }
        }
        this.current = current;
        this.steps = Map.copyOf(byVersion);
    }

    /** The newest schema version this chain reads. */
    public int current() {
        return current;
    }

    /**
     * The schema version a row is read as: its stored value, or 1 when it has none (rows written
     * before the column existed). A version below 1 or above {@link #current()} is refused.
     */
    public int effectiveVersion(Integer stored) {
        if (stored == null) {
            return 1;
        }
        if (stored < 1) {
            throw new IllegalStateException("Unknown event schema version " + stored);
        }
        if (stored > current) {
            throw new UnsupportedEventSchemaVersionException(stored, current);
        }
        return stored;
    }

    /**
     * Applies the steps from the row's effective version up to {@link #current()}, in order. The
     * snapshot is changed in place; the caller passes a private tree.
     */
    public ObjectNode upcast(ObjectNode snapshot, Integer stored, long eventVersion) {
        ObjectNode result = snapshot;
        for (int v = effectiveVersion(stored); v < current; v++) {
            result = steps.get(v).apply(result, eventVersion);
        }
        return result;
    }
}
