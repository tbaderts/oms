package org.example.common.contracts;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.apache.avro.Schema;
import org.example.common.model.msg.Execution;
import org.example.common.model.msg.OrderExecution;
import org.example.common.model.msg.OrderMessage;
import org.junit.jupiter.api.Test;

/**
 * SPEC-0088: the order's transaction sequence ({@code txNr} = {@code order_events.version}) is
 * documented on every contract field that carries it, so a consumer can learn its meaning from the
 * contract alone.
 */
class SequenceFieldDocContractTest {

    private static final String EVENT_LOG_VERSION = "order_events.version";

    @Test
    void eventIdAndOrderVersionDocsNameTheEventLogVersion() {
        assertDocNames(OrderMessage.getClassSchema(), "eventId");
        assertDocNames(Execution.getClassSchema(), "orderVersion");
        assertDocNames(OrderExecution.getClassSchema(), "orderVersion");
    }

    @Test
    void queryTxNrIsDescribed() throws IOException {
        String orderDto = block(queryContract(), "\n    OrderDto:\n", "\n    ");
        String txNr = block(orderDto, "\n        txNr:\n", "\n        ");
        assertTrue(txNr.contains("description:"), "OrderDto.txNr has a description:\n" + txNr);
        assertTrue(txNr.contains("eventVersion"), "OrderDto.txNr names eventVersion:\n" + txNr);
        assertTrue(txNr.contains(EVENT_LOG_VERSION), "OrderDto.txNr names " + EVENT_LOG_VERSION + ":\n" + txNr);
    }

    private static void assertDocNames(Schema schema, String fieldName) {
        Schema.Field field = schema.getField(fieldName);
        assertNotNull(field, schema.getName() + "." + fieldName);
        String doc = field.doc();
        assertNotNull(doc, schema.getName() + "." + fieldName + " has a doc");
        assertTrue(doc.contains(EVENT_LOG_VERSION),
                schema.getName() + "." + fieldName + " doc names " + EVENT_LOG_VERSION + ": " + doc);
    }

    /**
     * The YAML block that starts at {@code start}, up to the next line indented exactly like
     * {@code siblingIndent} (the next schema or property at the same level).
     */
    private static String block(String text, String start, String siblingIndent) {
        int from = text.indexOf(start);
        assertTrue(from >= 0, "found " + start.strip());
        int cursor = from + start.length() - 1;
        while (true) {
            int next = text.indexOf(siblingIndent, cursor);
            if (next < 0) {
                return text.substring(from);
            }
            int after = next + siblingIndent.length();
            if (after < text.length() && text.charAt(after) != ' ' && text.charAt(after) != '\n') {
                return text.substring(from, next);
            }
            cursor = next + 1;
        }
    }

    private static String queryContract() throws IOException {
        try (InputStream in = SequenceFieldDocContractTest.class.getResourceAsStream(
                "/META-INF/oms-contracts/openapi/oms-query-api.yml")) {
            assertNotNull(in, "oms-query-api.yml in the contracts jar");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }
}
