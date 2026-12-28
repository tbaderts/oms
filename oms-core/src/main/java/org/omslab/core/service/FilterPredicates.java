package org.omslab.core.service;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.extern.slf4j.Slf4j;

/**
 * What a filter condition on a text, a number, a time or a list of enum values means in the order and the execution search
 * (SPEC-0170). The live filter of oms-streaming-service means the same; {@code filters/filter-cases.json}
 * in oms-contracts holds the cases both are tested with.
 *
 * <p>An operation other than those named is read as equals, and a malformed number or time is ignored, as
 * the query API says. A row without a value never matches.
 */
@Slf4j
final class FilterPredicates {

    private static final char ESCAPE = '\\';

    private FilterPredicates() {}

    /** {@code like} ignores case and takes its text literally; anything else is equals, case included. */
    static Predicate text(Root<?> root, String field, String op, String value, CriteriaBuilder cb) {
        Path<String> attribute = root.get(field);
        return "like".equals(op)
                ? cb.like(cb.lower(attribute), "%" + literal(value) + "%", ESCAPE)
                : cb.equal(attribute, value);
    }

    /** Numbers compare by value, in the attribute's own type: BigDecimal, or Long for versions and ids. */
    static Predicate number(Root<?> root, String field, String op, String value, CriteriaBuilder cb) {
        return Long.class.equals(root.get(field).getJavaType())
                ? compare(root.<Long>get(field), field, op, value, Long::valueOf, cb)
                : compare(root.<BigDecimal>get(field), field, op, value, BigDecimal::new, cb);
    }

    /**
     * Times compare in milliseconds, which is what the Kafka messages carry; the tables hold
     * microseconds. So a time {@code t} stands for its whole millisecond, written as a range on the
     * column so that an index can serve it.
     */
    static Predicate time(Root<?> root, String field, String op, String value, CriteriaBuilder cb) {
        Path<Instant> attribute = root.get(field);
        BiFunction<String, Instant, Predicate> single = (operation, t) -> {
            Instant next = t.plusMillis(1);
            return switch (operation) {
                case "gt" -> cb.greaterThanOrEqualTo(attribute, next);
                case "gte" -> cb.greaterThanOrEqualTo(attribute, t);
                case "lt" -> cb.lessThan(attribute, t);
                case "lte" -> cb.lessThan(attribute, next);
                default -> cb.and(cb.greaterThanOrEqualTo(attribute, t), cb.lessThan(attribute, next));
            };
        };
        return evaluate(field, op, value, raw -> Instant.parse(raw).truncatedTo(ChronoUnit.MILLIS), single, cb);
    }

    /** {@code in=a,b} is one of the values (SPEC-0175). A value that does not exist matches no row; the others still apply. */
    static Predicate enumIn(Root<?> root, String field, String value, CriteriaBuilder cb) {
        Path<?> attribute = root.get(field);
        Set<String> wanted = Stream.of(value.split(",")).map(String::trim).filter(name -> !name.isEmpty())
                .collect(Collectors.toSet());
        List<?> known = Stream.of(attribute.getJavaType().getEnumConstants())
                .filter(constant -> wanted.contains(((Enum<?>) constant).name()))
                .toList();
        if (known.size() < wanted.size()) {
            log.warn("Unknown value in a list matches nothing: {}={}", field, value);
        }
        return known.isEmpty() ? cb.disjunction() : attribute.in(known);
    }

    private static <T extends Comparable<? super T>> Predicate compare(Expression<T> attribute, String field,
            String op, String value, Function<String, T> parse, CriteriaBuilder cb) {
        return evaluate(field, op, value, parse, (operation, v) -> switch (operation) {
            case "gt" -> cb.greaterThan(attribute, v);
            case "gte" -> cb.greaterThanOrEqualTo(attribute, v);
            case "lt" -> cb.lessThan(attribute, v);
            case "lte" -> cb.lessThanOrEqualTo(attribute, v);
            default -> cb.equal(attribute, v);
        }, cb);
    }

    /** {@code between=a,b} is gte a and lte b, each only if given; the rest is a single comparison. */
    private static <T> Predicate evaluate(String field, String op, String value, Function<String, T> parse,
            BiFunction<String, T, Predicate> single, CriteriaBuilder cb) {
        try {
            if (!"between".equals(op)) {
                return single.apply(op, parse.apply(value.trim()));
            }
            String[] bounds = value.split(",", -1);
            if (bounds.length != 2) {
                log.warn("Invalid range ignored: {}={}", field, value);
                return cb.conjunction();
            }
            List<Predicate> given = new ArrayList<>();
            if (!bounds[0].isBlank()) {
                given.add(single.apply("gte", parse.apply(bounds[0].trim())));
            }
            if (!bounds[1].isBlank()) {
                given.add(single.apply("lte", parse.apply(bounds[1].trim())));
            }
            return cb.and(given.toArray(Predicate[]::new));
        } catch (NumberFormatException | DateTimeException e) {
            log.warn("Invalid filter value ignored: {}={}", field, value);
            return cb.conjunction();
        }
    }

    /** The text of a {@code like} as a pattern that matches it as it is: one % at each end dropped, the rest escaped. */
    private static String literal(String value) {
        String text = value.startsWith("%") ? value.substring(1) : value;
        text = text.endsWith("%") ? text.substring(0, text.length() - 1) : text;
        return text.toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
