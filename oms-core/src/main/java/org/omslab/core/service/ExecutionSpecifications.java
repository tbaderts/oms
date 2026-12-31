package org.omslab.core.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.omslab.common.model.Execution;
import org.springframework.data.jpa.domain.Specification;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.extern.slf4j.Slf4j;

/**
 * Dynamic filters for the execution search (SPEC-0070), in the order search's language
 * ({@link OrderSpecifications}): a parameter {@code field} means equals, {@code field__op} applies
 * {@code like}, {@code gt}, {@code gte}, {@code lt}, {@code lte} or {@code between} ({@code a,b},
 * either side may be empty). A parameter may have several values; each is a condition, and all apply. What a
 * condition on a text, number or time means is in {@link FilterPredicates}; enums compare by
 * equals and {@code in} (one of {@code a,b}). Unknown fields and blank values are
 * ignored, as in the order search. A malformed number or time is ignored too; an enum value that
 * does not exist matches nothing.
 *
 * @see <a href="file:///oms-knowledge-base/framework/query-engine.md">Query Engine</a>
 */
@Slf4j
public final class ExecutionSpecifications {

    /** How a field is compared. */
    public enum Kind {
        STRING,
        NUMBER,
        TIME,
        ENUM
    }

    /** One filter read from the request. */
    public record Filter(String field, String op, String value, Kind kind) {}

    /** Every field of an {@code ExecutionDto} a caller may filter on, in the contract's order. */
    static final Map<String, Kind> FILTERABLE = filterable();

    private ExecutionSpecifications() {}

    private static Map<String, Kind> filterable() {
        Map<String, Kind> fields = new LinkedHashMap<>();
        for (String f : List.of("execId", "orderId", "rootOrderId", "symbol", "securityId", "execType", "lastMkt",
                "lastCapacity")) {
            fields.put(f, Kind.STRING);
        }
        for (String f : List.of("id", "lastQty", "lastPx", "cumQty", "leavesQty", "avgPx", "orderVersion",
                "appliedAtOrderVersion", "reversedAtOrderVersion")) {
            fields.put(f, Kind.NUMBER);
        }
        fields.put("transactTime", Kind.TIME);
        fields.put("status", Kind.ENUM);
        fields.put("securityIdSource", Kind.ENUM);
        return Collections.unmodifiableMap(fields);
    }

    /** The filters in {@code params}, one for each value, in their order, skipping unknown fields and blank values. */
    public static List<Filter> parse(Map<String, List<String>> params) {
        List<Filter> filters = new ArrayList<>();
        params.forEach((key, values) -> values.forEach(value -> {
            if (value == null || value.isBlank()) {
                return;
            }
            String k = key.trim();
            int idx = k.indexOf("__");
            String field = idx > 0 ? k.substring(0, idx) : k;
            String op = idx > 0 ? k.substring(idx + 2) : "eq";
            Kind kind = FILTERABLE.get(field);
            if (kind == null) {
                log.warn("Unknown execution filter field ignored: {}", field);
                return;
            }
            filters.add(new Filter(field, op, value, kind));
        }));
        return filters;
    }

    /** All filters in {@code params}, combined with AND. */
    public static Specification<Execution> dynamic(Map<String, List<String>> params) {
        return (root, query, cb) -> cb.and(parse(params).stream()
                .map(f -> predicate(f, root, cb))
                .toArray(Predicate[]::new));
    }

    private static Predicate predicate(Filter f, Root<Execution> root, CriteriaBuilder cb) {
        return switch (f.kind()) {
            case STRING -> FilterPredicates.text(root, f.field(), f.op(), f.value(), cb);
            case NUMBER -> FilterPredicates.number(root, f.field(), f.op(), f.value(), cb);
            case TIME -> FilterPredicates.time(root, f.field(), f.op(), f.value(), cb);
            case ENUM -> "in".equals(f.op())
                    ? FilterPredicates.enumIn(root, f.field(), f.value(), cb)
                    : enumEquals(f, root, cb);
        };
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Predicate enumEquals(Filter f, Root<Execution> root, CriteriaBuilder cb) {
        Class type = root.get(f.field()).getJavaType();
        try {
            return cb.equal(root.get(f.field()), Enum.valueOf(type, f.value().trim()));
        } catch (IllegalArgumentException e) {
            // No execution has a value that does not exist.
            return cb.disjunction();
        }
    }
}
