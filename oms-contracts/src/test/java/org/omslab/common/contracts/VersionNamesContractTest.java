package org.omslab.common.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.AnnotatedElement;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.apache.avro.Schema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * SPEC-0190: the order's version has one name per role. An order and its events call it {@code version},
 * everything that refers to an order's version calls it {@code orderVersion} (with a prefix for a special
 * role), and {@code eventId} is the id of an {@code order_events} row.
 */
class VersionNamesContractTest {

    private static final List<String> OLD_NAMES = List.of(
            "txNr", "eventVersion", "sequenceNumber", "aggregateVersion", "aggregateId", "expectedVersion",
            "causedByVersion", "bustedAtVersion");

    private static final String CMD = "org.omslab.common.model.cmd.";
    private static final String QUERY = "org.omslab.common.model.query.";

    @ParameterizedTest
    @ValueSource(strings = {"src/main/avro", "src/main/openapi"})
    void noContractUsesAnOldName(String directory) throws IOException {
        try (Stream<Path> files = Files.list(Path.of(directory))) {
            for (Path file : files.toList()) {
                String text = Files.readString(file);
                for (String old : OLD_NAMES) {
                    assertFalse(text.contains(old), file + " still says " + old);
                }
            }
        }
    }

    @Test
    void anOrderMessageHasItsVersionAndItsEventId() throws Exception {
        assertRequiredLong("OrderMessage", "version", "order_events.version");
        assertRequiredLong("OrderMessage", "eventId", "identifies the event, not the message");
        assertFalse(fields("OrderMessage").contains("orderVersion"), "an order does not refer to itself");
    }

    @Test
    void anExecutionRefersToTheOrderVersionAndTheEvent() throws Exception {
        assertRequiredLong("OrderExecution", "orderVersion", "order_events.version");
        assertRequiredLong("OrderExecution", "eventId", "identifies the event, not the message");
        // Nullable here only because a venue's ExecutionCreateCmd embeds the record and knows neither value.
        Schema execution = CommandSchemaTest.classSchema("Execution");
        for (String name : List.of("orderVersion", "eventId")) {
            assertEquals("[\"null\",\"long\"]", execution.getField(name).schema().toString(), "Execution." + name);
            assertTrue(execution.getField(name).doc().contains("Always set on the executions topic"), name);
        }
        for (String record : List.of("Execution", "OrderExecution")) {
            assertFalse(fields(record).contains("version"), record + " has no version of its own");
        }
    }

    @Test
    void aCommandSeparatesTheApiVersionFromTheOrderVersion() throws Exception {
        for (Set<String> names : List.of(fields("CommandHeader"), properties(CMD + "Command"))) {
            assertTrue(names.containsAll(List.of("apiVersion", "expectedOrderVersion", "causationId")), names::toString);
            assertFalse(names.contains("version"), "a command has no field named version");
        }
        assertEquals("The eventId of the order event that caused this command.",
                CommandSchemaTest.classSchema("CommandHeader").getField("causationId").doc());
        assertTrue(properties(CMD + "CommandResult").contains("orderVersion"));
    }

    @Test
    void theOrderAndItsHistoryUseVersionAndEventId() throws Exception {
        assertTrue(properties(QUERY + "OrderDto").contains("version"));
        Set<String> event = properties(QUERY + "OrderEventDto");
        assertTrue(event.containsAll(List.of("eventId", "version", "command", "causedByOrderVersion")), event::toString);
        assertFalse(event.contains("transaction"), "the command of an event is called command");
    }

    @Test
    void everythingElseRefersToTheOrderVersion() throws Exception {
        Set<String> execution = properties(QUERY + "ExecutionDto");
        assertTrue(execution.containsAll(
                List.of("orderVersion", "appliedAtOrderVersion", "reversedAtOrderVersion")), execution::toString);
        assertTrue(properties(QUERY + "CommandLogEntryDto").contains("orderVersion"));
        for (String outbox : List.of(
                QUERY + "OutboxMessageDto", QUERY + "OutboxMessageDetailDto", CMD + "OutboxRedriveResult")) {
            Set<String> names = properties(outbox);
            assertTrue(names.containsAll(List.of("messageKey", "orderVersion")), () -> outbox + names);
            assertFalse(names.contains("key"), outbox + " calls its Kafka key messageKey");
        }
    }

    @Test
    void bothApisHaveANewMajorVersion() throws IOException {
        assertTrue(contract("oms-cmd-api.yml").contains("\n  version: 4.0.0\n"));
        assertTrue(contract("oms-query-api.yml").contains("\n  version: 5.0.0\n"));
    }

    private static void assertRequiredLong(String record, String name, String docPart) throws Exception {
        Schema.Field field = CommandSchemaTest.classSchema(record).getField(name);
        assertNotNull(field, record + "." + name);
        assertEquals(Schema.Type.LONG, field.schema().getType(), record + "." + name + " is a required long");
        assertFalse(field.hasDefaultValue(), record + "." + name + " has no default");
        assertTrue(field.doc() != null && field.doc().contains(docPart), record + "." + name + " doc: " + field.doc());
    }

    private static Set<String> fields(String record) throws Exception {
        return CommandSchemaTest.classSchema(record).getFields().stream().map(Schema.Field::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> properties(String type) throws ClassNotFoundException {
        Class<?> dto = Class.forName(type);
        return Stream.concat(Arrays.stream(dto.getDeclaredFields()), Arrays.stream(dto.getDeclaredMethods()))
                .map(member -> ((AnnotatedElement) member).getAnnotation(JsonProperty.class))
                .filter(annotation -> annotation != null)
                .map(JsonProperty::value)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static String contract(String file) throws IOException {
        try (InputStream in = VersionNamesContractTest.class.getResourceAsStream(
                "/META-INF/oms-contracts/openapi/" + file)) {
            assertNotNull(in, file);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }
}
