package org.example.common.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.avro.Schema;
import org.junit.jupiter.api.Test;

/**
 * SPEC-0029 AC-7: the expire and close commands exist in both contracts, like the other lifecycle
 * commands — in the command API's discriminator, and as Avro records with the header first.
 */
class LifecycleCommandsContractTest {

    private static final String CMD_MODEL = "org.example.common.model.cmd.";

    @Test
    void expireAndCloseInTheDiscriminator() throws Exception {
        String spec = commandContract();
        for (String command : List.of("OrderExpireCmd", "OrderCloseCmd")) {
            assertTrue(spec.contains("          " + command + ": '#/components/schemas/" + command + "'"),
                    command + " in the Command discriminator");
            Class<?> model = Class.forName(CMD_MODEL + command);
            assertEquals(Class.forName(CMD_MODEL + "Command"), model.getSuperclass(), command + " is a Command");
            assertEquals(String.class, model.getMethod("getOrderId").getReturnType());
            assertEquals(String.class, model.getMethod("getText").getReturnType());

            Schema record = CommandSchemaTest.classSchema(command);
            assertEquals(Schema.Type.STRING, record.getField("orderId").schema().getType(), command + ".orderId required");
            assertEquals(Schema.Type.UNION, record.getField("text").schema().getType(), command + ".text optional");
        }
    }

    /**
     * SPEC-0145 AC-8: a repeated command is recognised by its commandId, so every type must carry one.
     * A create is recognised by its session and client order id instead.
     */
    @Test
    void everyCommandButTheCreateRequiresACommandId() throws Exception {
        String spec = commandContract();
        Matcher mapping = Pattern.compile("^          (\\w+Cmd): '#/components/schemas/\\1'$", Pattern.MULTILINE).matcher(spec);
        List<String> types = mapping.results().map(type -> type.group(1)).toList();
        assertEquals(15, types.size(), "command types in the discriminator: " + types);
        for (String type : types) {
            assertEquals(!type.equals("OrderCreateCmd"), requiredFields(spec, type).contains("commandId"),
                    type + " requires commandId");
        }
    }

    /** The names in the {@code required} list of the command's own part of its {@code allOf}. */
    private static List<String> requiredFields(String spec, String type) {
        Matcher schema = Pattern.compile("^    " + type + ":\\n(?:(?:      .*)?\\n)*?          required:\\n((?:            - \\w+\\n)+)",
                Pattern.MULTILINE).matcher(spec);
        assertTrue(schema.find(), type + " has a required list");
        return schema.group(1).lines().map(line -> line.strip().substring(2)).toList();
    }

    private static String commandContract() throws IOException {
        try (InputStream in = LifecycleCommandsContractTest.class.getResourceAsStream("/META-INF/oms-contracts/openapi/oms-cmd-api.yml")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
