package org.example.oms.service;

import java.util.NoSuchElementException;

/**
 * No order has the orderId a query asked for (SPEC-0021 {@code getOrder}, {@code getOrderTree}); the
 * query API answers 404. Its own type, like {@code AdminNotFoundException}, so that a
 * {@link NoSuchElementException} from a programming error still surfaces as a server error.
 */
public class OrderNotFoundException extends NoSuchElementException {

    public OrderNotFoundException(String orderId) {
        super("order " + orderId + " not found");
    }
}
