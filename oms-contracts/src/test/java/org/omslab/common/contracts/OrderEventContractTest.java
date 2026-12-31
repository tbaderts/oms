package org.omslab.common.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.AnnotatedElement;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.junit.jupiter.api.Test;

/**
 * SPEC-0035 AC-1: the query contract declares an event-log entry with exactly the contracted
 * properties, and the eight event kinds as an enum.
 *
 * <p>Loads the generated classes by name, so a missing schema fails here with a message instead of
 * a compile error.
 */
class OrderEventContractTest {

    private static final String QUERY_MODEL = "org.omslab.common.model.query.";

    @Test
    void orderEventDtoHasContractedProperties() throws ClassNotFoundException {
        Class<?> dto = Class.forName(QUERY_MODEL + "OrderEventDto");
        Set<String> properties = new TreeSet<>();
        Stream.concat(Arrays.stream(dto.getDeclaredFields()), Arrays.stream(dto.getDeclaredMethods()))
                .map(member -> ((AnnotatedElement) member).getAnnotation(JsonProperty.class))
                .filter(annotation -> annotation != null)
                .forEach(annotation -> properties.add(annotation.value()));

        assertEquals(
                new TreeSet<>(List.of(
                        "eventId", "orderId", "version", "event", "commandId", "resultingState", "timeStamp",
                        "command", "orderSnapshot",
                        // SPEC-0049: who caused the event and what it changed
                        "correlationId", "causationId", "principal", "source", "changes",
                        // SPEC-0022: the tree it belongs to and the child event that caused it
                        "rootOrderId", "causedByOrderId", "causedByOrderVersion")),
                properties);
    }

    @Test
    void orderEventTypeHasTwentyFiveKinds() throws ClassNotFoundException {
        Class<?> type = Class.forName(QUERY_MODEL + "OrderEventType");
        List<String> values = Arrays.stream(type.getEnumConstants()).map(c -> ((Enum<?>) c).name()).toList();

        assertEquals(
                // EXP and CLOSE since SPEC-0029; the execution lifecycle events since SPEC-0044; the tree
                // events since SPEC-0022; replace and the tree's request answers since SPEC-0023;
                // the client's record of a market order's bust or correction since SPEC-0030
                List.of("NEW_ORDER", "ACK", "PARTIAL_FILL", "FILL", "CXL", "REJ", "CXL_REQUEST", "CXL_REJ", "EXP", "CLOSE",
                        "EXEC_BUST", "EXEC_CORRECT", "EXEC_WHACK", "PLACE", "CHILD_REJ", "CHILD_CXL", "CHILD_EXP",
                        "REPLACE_REQUEST", "REPLACE", "REPLACE_REJ", "CHILD_CXL_REJ", "CHILD_REPLACE", "CHILD_REPLACE_REJ",
                        "CHILD_EXEC_BUST", "CHILD_EXEC_CORRECT"),
                values);
    }
}
