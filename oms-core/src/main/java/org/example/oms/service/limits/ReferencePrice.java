package org.example.oms.service.limits;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;

/**
 * The reference price that values a MARKET order for the pre-trade limits (SPEC-0103): the price
 * service's last, or why there is none.
 *
 * @param price the positive last price, present only when {@code reason} is {@link Reason#QUOTED}
 * @param reason whether the symbol was quoted, has no quote, or the price service could not answer
 */
public record ReferencePrice(Optional<BigDecimal> price, Reason reason) {

    public enum Reason {
        /** The price service quoted a positive last price. */
        QUOTED,
        /** The price service has no positive price for the symbol (404, or no usable last). */
        NO_QUOTE,
        /** No connection, a timeout, a server error or an unreadable answer. */
        UNAVAILABLE
    }

    public ReferencePrice {
        Objects.requireNonNull(price, "price");
        Objects.requireNonNull(reason, "reason");
        if (price.isPresent() != (reason == Reason.QUOTED)) {
            throw new IllegalArgumentException("a price is present exactly when quoted: " + price + ", " + reason);
        }
    }

    public static ReferencePrice quoted(BigDecimal price) {
        return new ReferencePrice(Optional.of(price), Reason.QUOTED);
    }

    public static ReferencePrice noQuote() {
        return new ReferencePrice(Optional.empty(), Reason.NO_QUOTE);
    }

    public static ReferencePrice unavailable() {
        return new ReferencePrice(Optional.empty(), Reason.UNAVAILABLE);
    }
}
