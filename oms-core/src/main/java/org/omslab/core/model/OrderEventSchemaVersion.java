package org.omslab.core.model;

/**
 * The current schema version of an event's command and snapshot JSON (SPEC-0024). One place knows
 * it, so the version bump is a change to this class beside the upcast step registered in
 * {@code org.omslab.core.service.eventlog.SnapshotUpcasters}, not a scatter of literals; the rule
 * for older rows is documented in oms-knowledge-base/architecture/concepts/event-sourcing.md.
 *
 * <ul>
 *   <li>1: rows written before the column existed (null) and up to SPEC-0111;
 *   <li>2 (SPEC-0111): a snapshot's {@code txNr} is the event version. The v1 → v2 step,
 *       {@code TxNrIsEventVersionStep}, sets it on older rows; it is the identity on commands.
 * </ul>
 */
public final class OrderEventSchemaVersion {

    public static final int CURRENT = 2;

    private OrderEventSchemaVersion() {
    }
}
