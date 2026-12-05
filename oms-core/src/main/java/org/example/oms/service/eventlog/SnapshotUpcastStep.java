package org.example.oms.service.eventlog;

import tools.jackson.databind.node.ObjectNode;

/**
 * One upcast step of the stored order snapshot JSON, from schema version {@link #fromVersion()} to
 * the next (SPEC-0111). Steps are registered in {@link SnapshotUpcasters#STEPS} and applied in
 * version order by {@link SnapshotUpcastChain} before the JSON becomes an {@code Order}.
 */
public interface SnapshotUpcastStep {

    /** The schema version this step reads; it produces {@code fromVersion() + 1}. */
    int fromVersion();

    /**
     * A pure JSON transformation of one snapshot. It may change and return its argument (the caller
     * passes a private tree); it reads nothing but the snapshot and the row's event version.
     */
    ObjectNode apply(ObjectNode snapshot, long eventVersion);
}
