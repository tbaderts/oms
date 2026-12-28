package org.example.streaming.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/**
 * SPEC-0170 AC-9: a stream can be filtered on exactly the fields of the shared cases, with the same kinds
 * and enum values. oms-core's MetamodelServiceTest compares the same list with what the UI offers.
 */
class FilterFieldsTest {

    @Test
    void theLiveFilterAcceptsTheFieldsOfTheSharedCases() throws IOException {
        JsonNode cases = FilterCasesTest.cases();

        assertEquals(shared(cases.path("orders")), accepted(FilterFields.ORDERS));
        assertEquals(shared(cases.path("executions")), accepted(FilterFields.EXECUTIONS));
    }

    /** A field added to both lists without cases, or an operator that never matches, would otherwise pass. */
    @Test
    void everyFieldHasAMatchingCaseForEachOfItsOperators() throws IOException {
        JsonNode cases = FilterCasesTest.cases();

        assertEquals(Set.of(), withoutAMatch(FilterFields.ORDERS, cases.path("orders")));
        assertEquals(Set.of(), withoutAMatch(FilterFields.EXECUTIONS, cases.path("executions")));
    }

    private static <T> Set<String> withoutAMatch(Map<String, FilterFields.Field<T>> fields, JsonNode section) {
        Set<String> missing = new TreeSet<>();
        fields.forEach((name, field) -> field.kind().operators().forEach(operator -> missing.add(name + " " + operator)));
        for (JsonNode c : section.path("cases")) {
            if (c.path("matches").asBoolean()) {
                c.path("where").forEach(condition ->
                        missing.remove(condition.path(0).asString() + " " + condition.path(1).asString()));
            }
        }
        return missing;
    }

    private static <T> Map<String, String> accepted(Map<String, FilterFields.Field<T>> fields) {
        return fields.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                e -> e.getValue().kind() + " " + e.getValue().kind().operators().stream().sorted().toList()
                        + " " + e.getValue().values()));
    }

    private static Map<String, String> shared(JsonNode section) {
        Map<String, String> fields = new HashMap<>();
        for (JsonNode field : section.path("fields")) {
            String kind = field.path("kind").asString();
            String operators = switch (kind) {
                case "text" -> "[EQ, LIKE]";
                case "enum" -> "[EQ, IN]";
                default -> "[EQ, GT, GTE, LT, LTE, BETWEEN]";
            };
            List<String> values = field.path("values").values().stream().map(JsonNode::asString).toList();
            fields.put(field.path("name").asString(), kind.toUpperCase(java.util.Locale.ROOT) + " " + operators + " " + values);
        }
        return fields;
    }
}
