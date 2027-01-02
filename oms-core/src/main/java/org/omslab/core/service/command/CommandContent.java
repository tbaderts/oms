package org.omslab.core.service.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.omslab.common.model.cmd.Command;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Tells a repeat of a command from another command that reuses its commandId (SPEC-0205): compares
 * the command stored with the event it appended to the one that arrived.
 *
 * <p>What says who sent the command, when and why does not count, nor do a venue's free text and
 * time, which may differ when it resends. Of a fill only what identifies it and decides quantity and
 * money counts. Numbers are compared by value, and a missing field equals a null one.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class CommandContent {

    private static final String TYPE = "type";
    private static final String EXECUTION = "execution";

    /** Fields that may differ in a repeat. Every other field counts, one added later included. */
    private static final Set<String> IGNORED = Set.of(
            "apiVersion", "commandId", "correlationId", "causationId", "sentAt", "expectedOrderVersion",
            "text", "transactTime");

    private static final List<String> OF_A_FILL = List.of("orderId", "execId", "lastQty", "lastPx");

    private final ObjectMapper objectMapper;

    /**
     * What differs, as {@code <field> <stored> -> <repeated>}, or empty when both are the same
     * command. A stored command that cannot be read counts as the same, as every repeated commandId
     * did before.
     */
    public Optional<String> difference(String storedJson, Command repeated) {
        JsonNode stored = read(storedJson);
        if (stored == null || !stored.isObject() || !stored.hasNonNull(TYPE)) {
            log.warn("The stored command of commandId {} cannot be read; its repeat is not compared", repeated.getCommandId());
            return Optional.empty();
        }
        JsonNode incoming = read(objectMapper.writerFor(Command.class).writeValueAsString(repeated));
        if (!stored.get(TYPE).equals(incoming.get(TYPE))) {
            return Optional.of(change(TYPE, stored.get(TYPE), incoming.get(TYPE)));
        }

        boolean fill = stored.path(EXECUTION).isObject() && incoming.path(EXECUTION).isObject();
        List<String> changes = fill
                ? changes(OF_A_FILL, stored.get(EXECUTION), incoming.get(EXECUTION))
                : changes(fieldsOf(stored, incoming), stored, incoming);
        return changes.isEmpty() ? Optional.empty() : Optional.of(String.join(", ", changes));
    }

    private static Iterable<String> fieldsOf(JsonNode stored, JsonNode incoming) {
        Set<String> fields = new TreeSet<>(stored.propertyNames());
        fields.addAll(incoming.propertyNames());
        fields.removeAll(IGNORED);
        return fields;
    }

    private static List<String> changes(Iterable<String> fields, JsonNode stored, JsonNode incoming) {
        List<String> changes = new ArrayList<>();
        for (String field : fields) {
            if (!same(stored.path(field), incoming.path(field))) {
                changes.add(change(field, stored.path(field), incoming.path(field)));
            }
        }
        return changes;
    }

    private static boolean same(JsonNode a, JsonNode b) {
        if (isAbsent(a) || isAbsent(b)) {
            return isAbsent(a) && isAbsent(b);
        }
        if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue()) == 0;
        }
        return a.equals(b);
    }

    private static String change(String field, JsonNode stored, JsonNode incoming) {
        return field + " " + text(stored) + " -> " + text(incoming);
    }

    private static String text(JsonNode value) {
        if (isAbsent(value)) {
            return "none";
        }
        if (value.isNumber()) {
            return value.decimalValue().stripTrailingZeros().toPlainString();
        }
        return value.isString() ? value.stringValue() : value.toString();
    }

    private static boolean isAbsent(JsonNode value) {
        return value.isNull() || value.isMissingNode();
    }

    /** With decimals as BigDecimal, so a quantity keeps every digit; null when it is not JSON. */
    private JsonNode read(String json) {
        try {
            return objectMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(json);
        } catch (JacksonException e) {
            log.debug("Not JSON", e);
            return null;
        }
    }
}
