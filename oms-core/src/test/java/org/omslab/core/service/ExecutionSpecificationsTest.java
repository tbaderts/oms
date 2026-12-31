package org.omslab.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.omslab.core.service.ExecutionSpecifications.Filter;
import org.omslab.core.service.ExecutionSpecifications.Kind;
import org.junit.jupiter.api.Test;

/** SPEC-0070 AC-2: the execution search reads filters in the order search's language. */
class ExecutionSpecificationsTest {

    @Test
    void readsFieldOperatorAndKind() {
        Map<String, List<String>> params = new LinkedHashMap<>();
        params.put("orderId", List.of("ORD-1"));
        params.put("symbol__like", List.of("%AA%"));
        params.put("lastQty__gte", List.of("10"));
        params.put("transactTime__between", List.of("2026-11-24T09:00:00Z,2026-11-24T10:00:00Z"));
        params.put("status", List.of("BUSTED"));
        params.put("securityIdSource", List.of("ISIN"));
        params.put("orderVersion__lt", List.of("5"));

        assertEquals(
                List.of(
                        new Filter("orderId", "eq", "ORD-1", Kind.STRING),
                        new Filter("symbol", "like", "%AA%", Kind.STRING),
                        new Filter("lastQty", "gte", "10", Kind.NUMBER),
                        new Filter("transactTime", "between", "2026-11-24T09:00:00Z,2026-11-24T10:00:00Z", Kind.TIME),
                        new Filter("status", "eq", "BUSTED", Kind.ENUM),
                        new Filter("securityIdSource", "eq", "ISIN", Kind.ENUM),
                        new Filter("orderVersion", "lt", "5", Kind.NUMBER)),
                ExecutionSpecifications.parse(params));
    }

    @Test
    void ignoresUnknownFieldsAndBlankValues() {
        Map<String, List<String>> params = new LinkedHashMap<>();
        params.put("side", List.of("BUY")); // an order field, not an execution's
        params.put("nonsense__gt", List.of("1"));
        params.put("execId", List.of(" "));
        params.put("lastMkt", List.of("XNAS"));

        assertEquals(List.of(new Filter("lastMkt", "eq", "XNAS", Kind.STRING)), ExecutionSpecifications.parse(params));
    }

    /** SPEC-0170 AC-3 */
    @Test
    void readsEveryValueOfAField() {
        assertEquals(
                List.of(new Filter("symbol", "like", "A", Kind.STRING), new Filter("symbol", "like", "B", Kind.STRING)),
                ExecutionSpecifications.parse(Map.of("symbol__like", List.of("A", "B"))));
    }

    @Test
    void knowsEveryResponseField() {
        assertEquals(
                List.of("execId", "orderId", "rootOrderId", "symbol", "securityId", "execType", "lastMkt",
                        "lastCapacity", "id", "lastQty", "lastPx", "cumQty", "leavesQty", "avgPx", "orderVersion",
                        "appliedAtOrderVersion", "reversedAtOrderVersion",
                        "transactTime", "status", "securityIdSource"),
                List.copyOf(ExecutionSpecifications.FILTERABLE.keySet()));
    }

    /** A user sort on a field with ties still pages stably: the newest stored fill breaks ties. */
    @Test
    void userSortEndsWithIdAsTieBreaker() {
        assertEquals(
                org.springframework.data.domain.Sort.by(
                        org.springframework.data.domain.Sort.Order.asc("lastPx"),
                        org.springframework.data.domain.Sort.Order.desc("id")),
                ExecutionQueryService.sortOf("lastPx,ASC"));
        assertEquals(
                org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Order.desc("id")),
                ExecutionQueryService.sortOf(null));
    }
}
