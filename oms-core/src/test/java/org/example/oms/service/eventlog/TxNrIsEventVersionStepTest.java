package org.example.oms.service.eventlog;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** SPEC-0111 AC-1: the v1 → v2 step makes a snapshot's {@code txNr} the event version. */
class TxNrIsEventVersionStepTest {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private final TxNrIsEventVersionStep step = new TxNrIsEventVersionStep();

    private static ObjectNode snapshot(String json) {
        return (ObjectNode) JSON.readTree(json);
    }

    @Test
    void readsVersionOne() {
        assertEquals(1, step.fromVersion());
    }

    @Test
    void setsTxNrToTheEventVersion() {
        ObjectNode upcast = step.apply(snapshot("{\"orderId\":\"O-1\",\"txNr\":17,\"cumQty\":1.50}"), 3);

        assertEquals(3, upcast.get("txNr").asLong());
        assertEquals("O-1", upcast.get("orderId").asString());
        assertEquals("1.50", upcast.get("cumQty").decimalValue().toPlainString());
        assertEquals(3, upcast.size(), "no field is added or dropped");
    }

    @Test
    void isIdempotentOnACompliantSnapshot() {
        ObjectNode compliant = snapshot("{\"orderId\":\"O-1\",\"txNr\":4}");

        ObjectNode once = step.apply(compliant.deepCopy(), 4);
        ObjectNode twice = step.apply(once.deepCopy(), 4);

        assertEquals(compliant, once);
        assertEquals(once, twice);
    }

    @Test
    void setsTxNrWhenAbsent() {
        ObjectNode upcast = step.apply(snapshot("{\"orderId\":\"O-1\"}"), 2);

        assertEquals(2, upcast.get("txNr").asLong());
    }
}
