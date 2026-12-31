package org.omslab.core.model;

/**
 * The current schema version of an event's command and snapshot JSON (SPEC-0024). One place knows
 * it, so the version bump is a change to this class beside the upcast step registered in
 * {@code org.omslab.core.service.eventlog.SnapshotUpcasters}, not a scatter of literals; the rule
 * for older rows is documented in oms-knowledge-base/architecture/concepts/event-sourcing.md.
 *
 * <p>1 (SPEC-0190): the numbering starts again with this version, because changelog 039 refuses a
 * database that holds older events. A row without a schema version is read as 1.
 */
public final class OrderEventSchemaVersion {

    public static final int CURRENT = 1;

    private OrderEventSchemaVersion() {
    }
}
