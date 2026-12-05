package org.example.oms.service.eventlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** SPEC-0111 AC-6, AC-7: the chain is validated when built, and refuses rows it cannot read. */
class SnapshotUpcastChainTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** A step that appends its version to a "trail" field, so the order of application shows. */
    private record Trail(int fromVersion) implements SnapshotUpcastStep {
        @Override
        public ObjectNode apply(ObjectNode snapshot, long eventVersion) {
            snapshot.put("trail", snapshot.path("trail").asString("") + fromVersion);
            return snapshot;
        }
    }

    @Test
    void refusesAChainWithAMissingStep() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new SnapshotUpcastChain(List.of(new Trail(1)), 3));

        assertEquals("No upcast step from schema version 2 to 3 (CURRENT is 3)", e.getMessage());
    }

    @Test
    void refusesAChainMissingItsFirstStep() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new SnapshotUpcastChain(List.of(new Trail(2)), 3));

        assertEquals("No upcast step from schema version 1 to 2 (CURRENT is 3)", e.getMessage());
    }

    @Test
    void refusesDuplicateSteps() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new SnapshotUpcastChain(List.of(new Trail(1), new Trail(1)), 2));

        assertEquals("Two upcast steps from schema version 1", e.getMessage());
    }

    @Test
    void refusesAStepBeyondCurrent() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new SnapshotUpcastChain(List.of(new Trail(1), new Trail(2)), 2));

        assertEquals("Upcast step v2→v3 is beyond CURRENT 2", e.getMessage());
    }

    @Test
    void refusesACurrentBelowOne() {
        assertThrows(IllegalStateException.class, () -> new SnapshotUpcastChain(List.of(), 0));
    }

    @Test
    void aChainWithoutStepsReadsOnlyVersionOne() {
        SnapshotUpcastChain chain = new SnapshotUpcastChain(List.of(), 1);

        assertEquals(1, chain.current());
        assertEquals(1, chain.effectiveVersion(null));
    }

    @Test
    void refusesANewerVersionNamingBoth() {
        SnapshotUpcastChain chain = new SnapshotUpcastChain(List.of(new Trail(1)), 2);

        UnsupportedEventSchemaVersionException e =
                assertThrows(UnsupportedEventSchemaVersionException.class, () -> chain.effectiveVersion(3));

        assertEquals(3, e.storedVersion());
        assertEquals(2, e.currentVersion());
        assertTrue(e.getMessage().contains("3") && e.getMessage().contains("CURRENT 2"), e.getMessage());
    }

    @Test
    void readsANullVersionAsOne() {
        assertEquals(1, new SnapshotUpcastChain(List.of(new Trail(1)), 2).effectiveVersion(null));
    }

    @Test
    void refusesAVersionBelowOne() {
        SnapshotUpcastChain chain = new SnapshotUpcastChain(List.of(new Trail(1)), 2);

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> chain.effectiveVersion(0));

        assertEquals("Unknown event schema version 0", e.getMessage());
    }

    @Test
    void appliesTheStepsInVersionOrderFromTheStoredVersion() {
        SnapshotUpcastChain chain = new SnapshotUpcastChain(List.of(new Trail(3), new Trail(1), new Trail(2)), 4);

        assertEquals("123", chain.upcast(JSON.createObjectNode(), null, 1).get("trail").asString());
        assertEquals("23", chain.upcast(JSON.createObjectNode(), 2, 1).get("trail").asString());
        assertEquals("3", chain.upcast(JSON.createObjectNode(), 3, 1).get("trail").asString());
        assertTrue(chain.upcast(JSON.createObjectNode(), 4, 1).isEmpty(), "a CURRENT row is not changed");
    }
}
