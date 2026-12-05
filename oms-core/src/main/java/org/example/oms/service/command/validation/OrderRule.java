package org.example.oms.service.command.validation;

import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * One named order rule (SPEC-0102). {@code appliesTo} selects the orders it is evaluated for;
 * {@code check} is true when the order passes; {@code message} builds the refusal text when it does not.
 */
public record OrderRule(
        String id,
        Predicate<OrderRuleInput> appliesTo,
        Predicate<OrderRuleInput> check,
        Function<OrderRuleInput, String> message) {

    /** A rule evaluated for every order, with a fixed refusal message. */
    static OrderRule always(String id, Predicate<OrderRuleInput> check, String message) {
        return new OrderRule(id, input -> true, check, input -> message);
    }

    /** A rule evaluated for the orders {@code appliesTo} selects, with a fixed refusal message. */
    static OrderRule when(String id, Predicate<OrderRuleInput> appliesTo, Predicate<OrderRuleInput> check, String message) {
        return new OrderRule(id, appliesTo, check, input -> message);
    }

    /** The refusal message, or empty when the rule does not apply or the order passes. */
    public Optional<String> evaluate(OrderRuleInput input) {
        if (!appliesTo.test(input) || check.test(input)) {
            return Optional.empty();
        }
        return Optional.of(message.apply(input));
    }
}
