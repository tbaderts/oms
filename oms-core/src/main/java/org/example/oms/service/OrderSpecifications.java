package org.example.oms.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.example.common.model.Order;
import org.springframework.data.jpa.domain.Specification;

import lombok.extern.slf4j.Slf4j;

/**
 * Utility builder producing JPA Specifications for dynamic Order queries. Supports a minimal set of
 * operations (eq, like, gt, gte, lt, lte, between, in) and a few typed fields.
 *
 * <p>Supported query operations:
 * <ul>
 *   <li>String fields: eq, like</li>
 *   <li>Numeric fields: eq, gt, gte, lt, lte, between</li>
 *   <li>Date fields: eq, gt, gte, lt, lte, between</li>
 *   <li>Enum fields: eq, in</li>
 * </ul>
 *
 * <p>A parameter may have several values; each is a condition, and all apply (SPEC-0170). What a condition on
 * a text, number or time means is in {@link FilterPredicates}, shared with the execution search.
 *
 * @see <a href="file:///oms-knowledge-base/framework/query-engine.md">Query Engine - Order search</a>
 * @see <a href="file:///oms-knowledge-base/domain/model/domain-model.md">Domain Model - Queryable Fields</a>
 */
@Slf4j
public final class OrderSpecifications {

    private OrderSpecifications() {}

    public static Specification<Order> dynamic(Map<String, List<String>> params) {
        List<Specification<Order>> specs = new ArrayList<>();

        params.forEach(
                (k, values) -> values.forEach(v -> {
                    if (v == null || v.isBlank()) return;
                    String key = k.trim();
                    String field;
                    String op;
                    int idx = key.indexOf("__");
                    if (idx > 0) {
                        field = key.substring(0, idx);
                        op = key.substring(idx + 2);
                    } else {
                        field = key;
                        op = "eq";
                    }
                    switch (field) {
                        case "orderId",
                                        "rootOrderId",
                                        "parentOrderId",
                                        "clOrdId",
                                        "account",
                                        "symbol",
                                        "securityId" ->
                                specs.add((root, query, cb) -> FilterPredicates.text(root, field, op, v, cb));
                        case "id", "price", "orderQty", "cashOrderQty" ->
                                specs.add((root, query, cb) -> FilterPredicates.number(root, field, op, v, cb));
                        case "sendingTime",
                                        "transactTime",
                                        "expireTime",
                                        "orderReceivedTime",
                                        "ackTime",
                                        "marketSendTime",
                                        "marketAckTime" ->
                                specs.add((root, query, cb) -> FilterPredicates.time(root, field, op, v, cb));
                        case "side", "ordType", "state", "cancelState" ->
                                specs.add("in".equals(op)
                                        ? (root, query, cb) -> FilterPredicates.enumIn(root, field, v, cb)
                                        : buildEnum(field, v));
                        default ->
                                log.warn("Unknown filter field ignored: {}", field);
                    }
                }));

        return specs.stream().reduce(all(), Specification::and);
    }

    private static Specification<Order> all() {
        return (r, q, cb) -> cb.conjunction();
    }

    private static Specification<Order> buildEnum(String field, String value) {
        return (root, query, cb) -> {
            try {
                Class<?> javaType = root.get(field).getJavaType();
                if (!javaType.isEnum()) {
                    return cb.conjunction();
                }
                @SuppressWarnings({"rawtypes", "unchecked"})
                Enum enumValue =
                        Enum.valueOf((Class<? extends Enum>) javaType.asSubclass(Enum.class), value);
                return cb.equal(root.get(field), enumValue);
            } catch (IllegalArgumentException ex) {
                log.warn("Invalid enum filter value for field {}: {}", field, value);
                return cb.conjunction();
            }
        };
    }
}
