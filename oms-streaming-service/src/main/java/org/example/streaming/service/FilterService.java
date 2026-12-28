package org.example.streaming.service;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import org.example.streaming.model.ExecutionDto;
import org.example.streaming.model.ExecutionEvent;
import org.example.streaming.model.FilterCondition;
import org.example.streaming.model.FilterCondition.Operator;
import org.example.streaming.model.OrderDto;
import org.example.streaming.model.OrderEvent;
import org.example.streaming.model.StreamFilter;
import org.springframework.stereotype.Service;

/**
 * Turns a subscription's filter into a predicate for live orders and fills.
 *
 * <p>A condition means what it means in oms-core's search, which answers the snapshot (SPEC-0170); the two
 * are tested with the same cases, {@code filters/filter-cases.json} in oms-contracts:
 * <ul>
 *   <li>EQ on a text is exact; LIKE is contains, ignores case and takes its text literally, except that one
 *       {@code %} at each end is dropped;
 *   <li>numbers compare by value and times in milliseconds;
 *   <li>BETWEEN includes both bounds and may have only one;
 *   <li>IN, for enum fields, is one of a comma-separated list (SPEC-0175);
 *   <li>all conditions apply, and a row without a value matches none on it.
 * </ul>
 *
 * <p>The filter is checked and its values are read once, here. One that cannot be answered like the search
 * does is refused with a {@link FilterRefusedException}.
 */
@Service
public class FilterService {

    private static final int SHOWN_LENGTH = 50;

    /** @throws FilterRefusedException if the filter cannot be applied as the search applies it */
    public Predicate<OrderEvent> createOrderEventPredicate(StreamFilter filter) {
        if (filter == null || filter.isEmpty()) {
            return event -> true;
        }
        Predicate<OrderDto> matches = compile(filter, FilterFields.ORDERS);
        return event -> event.getOrder() != null && matches.test(event.getOrder());
    }

    /** @throws FilterRefusedException if the filter cannot be applied as the search applies it */
    public Predicate<ExecutionEvent> createExecutionEventPredicate(StreamFilter filter) {
        if (filter == null || filter.isEmpty()) {
            return event -> true;
        }
        Predicate<ExecutionDto> matches = compile(filter, FilterFields.EXECUTIONS);
        return event -> event.getExecution() != null && matches.test(event.getExecution());
    }

    private static <T> Predicate<T> compile(StreamFilter filter, Map<String, FilterFields.Field<T>> fields) {
        List<FilterCondition> conditions = filter.getFilters();
        if (filter.getLogicalOperator() == StreamFilter.LogicalOperator.OR && conditions.size() > 1) {
            throw new FilterRefusedException("OR", "conditions can only be combined with AND");
        }
        return conditions.stream().map(condition -> compile(condition, fields)).reduce(row -> true, Predicate::and);
    }

    private static <T> Predicate<T> compile(FilterCondition condition, Map<String, FilterFields.Field<T>> fields) {
        if (condition == null || condition.getField() == null || !fields.containsKey(condition.getField())) {
            throw refused(condition, "not a field that can be filtered");
        }
        FilterFields.Field<T> field = fields.get(condition.getField());
        Operator operator = operatorOf(condition);
        if (!field.kind().operators().contains(operator)) {
            throw refused(condition, "operator not available for this field");
        }
        return switch (field.kind()) {
            case TEXT -> on(field.read(), text(condition, operator));
            case ENUM -> on(field.read(), oneOf(condition, operator, field.values()));
            case NUMBER -> on(field.read(),
                    FilterService.<BigDecimal>compare(condition, operator, BigDecimal::new, "not a number"));
            case TIME -> on(field.read().andThen(FilterService::toMillis),
                    FilterService.<Instant>compare(condition, operator, raw -> toMillis(Instant.parse(raw)), "not a time"));
        };
    }

    /** The value's predicate as one of the row; a row without the value does not match. */
    @SuppressWarnings("unchecked") // FilterFields pairs each kind with a reader of its type
    private static <T, V> Predicate<T> on(Function<T, ?> read, Predicate<V> matches) {
        return row -> {
            V value = (V) read.apply(row);
            return value != null && matches.test(value);
        };
    }

    private static Predicate<String> text(FilterCondition condition, Operator operator) {
        String value = given(condition, condition.getValue());
        if (operator == Operator.EQ) {
            return value::equals;
        }
        String text = value.startsWith("%") ? value.substring(1) : value;
        String part = (text.endsWith("%") ? text.substring(0, text.length() - 1) : text).toLowerCase(Locale.ROOT);
        return shown -> shown.toLowerCase(Locale.ROOT).contains(part);
    }

    private static Predicate<String> oneOf(FilterCondition condition, Operator operator, List<String> values) {
        String value = given(condition, condition.getValue());
        if (operator == Operator.EQ) {
            if (!values.contains(value)) {
                throw refused(condition, "not one of " + String.join(", ", values));
            }
            return value::equals;
        }
        Set<String> wanted = Set.copyOf(
                Arrays.stream(value.split(",")).map(String::trim).filter(FilterService::isGiven).toList());
        if (wanted.isEmpty()) {
            throw refused(condition, "no value");
        }
        wanted.stream().filter(name -> !values.contains(name)).sorted().findFirst().ifPresent(unknown -> {
            throw refused(condition, "\"" + shown(unknown) + "\" is not one of " + String.join(", ", values));
        });
        return wanted::contains;
    }

    private static <V extends Comparable<? super V>> Predicate<V> compare(
            FilterCondition condition, Operator operator, Function<String, V> parse, String unreadable) {
        Function<String, V> read = raw -> {
            try {
                return parse.apply(raw.trim());
            } catch (NumberFormatException | DateTimeException e) {
                throw refused(condition, unreadable);
            }
        };
        if (operator == Operator.BETWEEN) {
            String[] bounds = condition.bounds();
            V from = isGiven(bounds[0]) ? read.apply(bounds[0]) : null;
            V to = isGiven(bounds[1]) ? read.apply(bounds[1]) : null;
            if (from == null && to == null) {
                throw refused(condition, "no value");
            }
            return shown -> (from == null || shown.compareTo(from) >= 0) && (to == null || shown.compareTo(to) <= 0);
        }
        V value = read.apply(given(condition, condition.getValue()));
        return switch (operator) {
            case GT -> shown -> shown.compareTo(value) > 0;
            case GTE -> shown -> shown.compareTo(value) >= 0;
            case LT -> shown -> shown.compareTo(value) < 0;
            case LTE -> shown -> shown.compareTo(value) <= 0;
            default -> shown -> shown.compareTo(value) == 0;
        };
    }

    /** The messages carry milliseconds, the tables more: both sides are compared in milliseconds. */
    private static Instant toMillis(Object time) {
        return time == null ? null : ((Instant) time).truncatedTo(ChronoUnit.MILLIS);
    }

    private static Operator operatorOf(FilterCondition condition) {
        return condition.getOperator() != null ? condition.getOperator() : Operator.EQ;
    }

    private static boolean isGiven(String value) {
        return value != null && !value.isBlank();
    }

    private static String given(FilterCondition condition, String value) {
        if (!isGiven(value)) {
            throw refused(condition, "no value");
        }
        return value;
    }

    private static FilterRefusedException refused(FilterCondition condition, String reason) {
        if (condition == null) {
            return new FilterRefusedException("an empty condition", reason);
        }
        String shown = shown(condition.getField()) + " " + operatorOf(condition) + " \"" + shown(condition.getValue()) + "\"";
        return new FilterRefusedException(
                condition.getValue2() == null ? shown : shown + " and \"" + shown(condition.getValue2()) + "\"", reason);
    }

    /** A part of the client's condition for a message and the log: one line, and not too long. */
    private static String shown(String text) {
        if (text == null) {
            return "";
        }
        String line = text.replaceAll("\\p{Cntrl}", " ");
        return line.length() <= SHOWN_LENGTH ? line : line.substring(0, SHOWN_LENGTH) + "…";
    }
}
