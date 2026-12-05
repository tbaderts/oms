package org.example.oms.service.eventlog;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Schema version 1 → 2: a snapshot's {@code txNr} is the event version (SPEC-0111).
 *
 * <p>Before SPEC-0027 a snapshot's {@code txNr} was an older counter, not the version of the event
 * that stored it. Since SPEC-0027 the two are equal, so the step leaves every row written after it
 * untouched; it also sets {@code txNr} on a v1 snapshot that has none.
 */
public final class TxNrIsEventVersionStep implements SnapshotUpcastStep {

    @Override
    public int fromVersion() {
        return 1;
    }

    @Override
    public ObjectNode apply(ObjectNode snapshot, long eventVersion) {
        JsonNode stored = snapshot.get("txNr");
        boolean compliant = stored != null && stored.isIntegralNumber() && stored.asLong() == eventVersion;
        if (!compliant) {
            snapshot.put("txNr", eventVersion);
        }
        return snapshot;
    }
}
