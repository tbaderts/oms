package org.example.oms.service.eventlog;

import java.util.List;

import org.example.oms.model.OrderEventSchemaVersion;

/**
 * The one place the order snapshot upcast steps are registered (SPEC-0111), in any order; the chain
 * applies them by version. Adding a step means bumping {@link OrderEventSchemaVersion#CURRENT} and
 * adding the step here, as described under "Event schema versions and upcasting" in
 * oms-knowledge-base/architecture/concepts/state-store.md.
 */
public final class SnapshotUpcasters {

    /** Every production step, from version 1 to {@link OrderEventSchemaVersion#CURRENT}. */
    public static final List<SnapshotUpcastStep> STEPS = List.of(new TxNrIsEventVersionStep());

    private SnapshotUpcasters() {
    }
}
