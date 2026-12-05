package org.example.oms.service.command.validation;

import java.time.Instant;

import org.example.common.model.Order;

/**
 * What an order rule is evaluated against (SPEC-0102): the order, and the instant "now" is judged at,
 * the command's received time.
 */
public record OrderRuleInput(Order order, Instant receivedAt) {
}
