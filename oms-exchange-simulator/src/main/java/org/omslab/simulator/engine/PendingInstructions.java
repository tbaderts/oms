package org.omslab.simulator.engine;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.omslab.common.model.simulator.VenueInstruction;

/**
 * The instructions that no order has used yet (SPEC-0200), by the order's session and client order id.
 * Beyond {@link #LIMIT} the oldest is dropped. Engine thread only.
 */
final class PendingInstructions {

    static final int LIMIT = 1_000;

    private record Key(String sessionId, String clOrdId) {}

    private final Map<Key, VenueInstruction> pending = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, VenueInstruction> eldest) {
            return size() > LIMIT;
        }
    };

    void add(VenueInstruction instruction) {
        pending.put(new Key(instruction.getSessionId(), instruction.getClOrdId()), instruction);
    }

    /** The order's instruction, which is used up by this, or null. */
    VenueInstruction take(String sessionId, String clOrdId) {
        return pending.remove(new Key(sessionId, clOrdId));
    }

    List<VenueInstruction> all() {
        return List.copyOf(pending.values());
    }
}
