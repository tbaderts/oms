package org.example.oms.service.limits;

import java.util.Optional;

import org.example.oms.service.command.BeforeTransaction;

/**
 * The reference price fetched for the command this thread dispatches, before its transaction began
 * (SPEC-0138). {@link PreTradeLimitService#checkPrice} uses it instead of calling the price service
 * inside the transaction, when the symbol is the order's.
 */
public final class PrefetchedReferencePrice {

    private record Bound(String symbol, ReferencePrice price) {
    }

    private static final ThreadLocal<Bound> CURRENT = new ThreadLocal<>();

    private PrefetchedReferencePrice() {
    }

    /** Binds the price of {@code symbol} to this thread until the returned scope is closed. */
    public static BeforeTransaction.Scope bind(String symbol, ReferencePrice price) {
        Bound outer = CURRENT.get();
        CURRENT.set(new Bound(symbol, price));
        return () -> {
            if (outer == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(outer);
            }
        };
    }

    /** The price bound for {@code symbol}, if this thread has one. */
    public static Optional<ReferencePrice> of(String symbol) {
        Bound bound = CURRENT.get();
        return bound != null && bound.symbol().equals(symbol) ? Optional.of(bound.price()) : Optional.empty();
    }
}
