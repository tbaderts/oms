package org.omslab.common.contracts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/**
 * SPEC-0191: the query contract offers one read of the fills, {@code /executions/search}. The read model
 * {@code /executions} and its DTO are gone; a downstream system gets a fill with its order from the
 * {@code OrderExecution} message.
 */
class ExecutionSearchContractTest {

    @Test
    void executionsAreReadThroughTheSearchOnly() throws IOException {
        String spec = queryContract();
        assertTrue(spec.contains("\n  /executions/search:\n"), "path /executions/search");
        assertTrue(spec.contains("operationId: searchExecutions"), "operationId searchExecutions");
        assertFalse(spec.contains("\n  /executions:\n"), "path /executions");
        assertFalse(spec.contains("getExecutions"), "operationId getExecutions");
        assertFalse(spec.contains("ExecutionViewDto"), "schema ExecutionViewDto");
    }

    @Test
    void theFillViewHasNoGeneratedModel() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("org.omslab.common.model.query.ExecutionViewDto"));
    }

    private static String queryContract() throws IOException {
        try (InputStream in = ExecutionSearchContractTest.class.getResourceAsStream(
                "/META-INF/oms-contracts/openapi/oms-query-api.yml")) {
            assertNotNull(in, "oms-query-api.yml in the contracts jar");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }
}
