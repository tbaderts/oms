package org.omslab.common.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import jakarta.validation.constraints.NotNull;

/**
 * SPEC-0025 AC-2: the command API's {@code Command} base carries the header fields every Kafka
 * command has, as optional properties, and the API version records the addition.
 */
class CommandBaseContractTest {

    private static final String CMD_MODEL = "org.omslab.common.model.cmd.";

    @Test
    void baseCarriesHeaderFields() throws Exception {
        Class<?> base = Class.forName(CMD_MODEL + "Command");
        assertEquals(String.class, getter(base, "getCommandId").getReturnType());
        assertEquals(String.class, getter(base, "getCorrelationId").getReturnType());
        assertEquals(String.class, getter(base, "getCausationId").getReturnType());
        assertEquals(OffsetDateTime.class, getter(base, "getSentAt").getReturnType());

        // Optional: only the discriminator is required.
        assertTrue(getter(base, "getType").isAnnotationPresent(NotNull.class), "type is required");
        for (String optional : List.of("getCommandId", "getCorrelationId", "getCausationId", "getSentAt")) {
            assertFalse(getter(base, optional).isAnnotationPresent(NotNull.class), optional + " is optional");
        }

        // The lifecycle commands inherit commandId rather than declaring their own.
        for (String lifecycle : List.of("OrderRejectCmd", "OrderCancelCmd", "OrderCancelRequestCmd", "OrderCancelRejectCmd")) {
            Class<?> type = Class.forName(CMD_MODEL + lifecycle);
            assertEquals(base, type.getMethod("getCommandId").getDeclaringClass(), lifecycle + " inherits commandId");
        }
    }

    @Test
    void versionIs400() throws IOException {
        Matcher version = Pattern.compile("(?m)^info:\\s*\\n(?:\\s+.*\\n)*?\\s+version:\\s*(\\S+)").matcher(commandContract());
        assertTrue(version.find(), "info.version");
        // 3.3.0: the 409 response on /execute (SPEC-0046); 3.4.0: expectedVersion and eventVersion (SPEC-0050);
        // 3.5.0: OrderPlaceCmd, Order.leg and the 404 response (SPEC-0022);
        // 3.6.0: OrderReplaceRequestCmd and OrderReplaceCmd (SPEC-0023);
        // 3.7.0: ExecutionBustCmd, ExecutionWhackCmd, ExecutionCorrectCmd and Execution.execRefId (SPEC-0030);
        // 3.8.0: the bearerAuth security scheme, required globally (SPEC-0097);
        // 3.9.0: the 403 response on /execute and the role of each command type (SPEC-0098);
        // 3.10.0: the two Redrive operations and their result schemas (SPEC-0099);
        // 3.11.0: the refusals of a price beyond the client order's limit, descriptions only (SPEC-0178);
        // 4.0.0: apiVersion, expectedOrderVersion and orderVersion replace the old names (SPEC-0190)
        assertEquals("4.0.0", version.group(1));
    }

    /** SPEC-0098: /execute and every Admin operation document the 403 for a missing role. */
    @Test
    void forbiddenResponsesAreDocumented() throws IOException {
        String cmd = commandContract().replace("\r\n", "\n");
        assertTrue(cmd.contains("        '403':\n"), "403 on /execute");
        assertTrue(cmd.contains("urn:oms:error:forbidden"), "403 problem type on /execute");
        String query = contract("oms-query-api.yml").replace("\r\n", "\n");
        assertEquals(5, query.split("\\$ref: '#/components/responses/Forbidden'", -1).length - 1,
                "403 on each of the five Admin operations");
        assertTrue(query.contains("  responses:\n    Forbidden:\n"), "reusable Forbidden response");
    }

    @Test
    void bothApisRequireBearerAuth() throws IOException {
        for (String contract : List.of(commandContract(), contract("oms-query-api.yml"))) {
            String yaml = contract.replace("\r\n", "\n");
            assertTrue(yaml.contains("\nsecurity:\n  - bearerAuth: []\n"), "global bearerAuth requirement");
            assertTrue(yaml.contains("securitySchemes:\n    bearerAuth:\n      type: http\n      scheme: bearer\n"),
                    "bearerAuth scheme (http, bearer)");
        }
    }

    /**
     * SPEC-0050 AC-7: a command may say which order version it acted on, and the result says which
     * version the command produced. Both optional, additive.
     */
    @Test
    void expectedOrderVersionAndOrderVersionAreOptionalInt64() throws Exception {
        Class<?> base = Class.forName(CMD_MODEL + "Command");
        assertEquals(Long.class, getter(base, "getExpectedOrderVersion").getReturnType());
        assertFalse(getter(base, "getExpectedOrderVersion").isAnnotationPresent(NotNull.class), "expectedOrderVersion is optional");

        Class<?> result = Class.forName(CMD_MODEL + "CommandResult");
        assertEquals(Long.class, getter(result, "getOrderVersion").getReturnType());
        assertFalse(getter(result, "getOrderVersion").isAnnotationPresent(NotNull.class), "orderVersion is optional");

        org.apache.avro.Schema.Field header = org.omslab.common.model.msg.CommandHeader.getClassSchema().getField("expectedOrderVersion");
        assertTrue(header != null, "CommandHeader.expectedOrderVersion exists");
        assertEquals("[\"null\",\"long\"]", header.schema().toString(), "nullable long");
        assertTrue(header.hasDefaultValue() && header.defaultVal() == org.apache.avro.JsonProperties.NULL_VALUE, "default null");

        try (InputStream in = CommandBaseContractTest.class.getResourceAsStream("/META-INF/oms-contracts/openapi/oms-query-api.yml")) {
            String query = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(query.contains("Read-your-writes"), "the query contract documents read-your-writes on version");
        }
    }

    private static Method getter(Class<?> type, String name) throws NoSuchMethodException {
        return type.getDeclaredMethod(name);
    }

    private static String commandContract() throws IOException {
        return contract("oms-cmd-api.yml");
    }

    private static String contract(String file) throws IOException {
        try (InputStream in = CommandBaseContractTest.class.getResourceAsStream("/META-INF/oms-contracts/openapi/" + file)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
