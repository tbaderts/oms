package org.example.oms.service.execution;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.example.common.model.Order;

/**
 * The arithmetic of an order's running notional and of the average price derived from it (SPEC-0143):
 * the one place that states their scale and rounding.
 */
public final class Notional {

    /**
     * decimal(18,8) like a price, but an average is a quotient and generally needs rounding:
     * HALF_EVEN, so rounding errors do not drift in one direction (SPEC-0041).
     */
    private static final int PRICE_SCALE = 8;

    private Notional() {}

    /**
     * What one fill adds. The product of two decimal(18,8) values is exact at
     * {@link Order#NOTIONAL_SCALE}, so any rounding would be a bug: UNNECESSARY makes it fail.
     */
    public static BigDecimal of(BigDecimal lastQty, BigDecimal lastPx) {
        return lastQty.multiply(lastPx).setScale(Order.NOTIONAL_SCALE, RoundingMode.UNNECESSARY);
    }

    /** The average price of {@code cumQty} executed for {@code notional}; null when nothing is executed. */
    public static BigDecimal avgPx(BigDecimal notional, BigDecimal cumQty) {
        return cumQty.signum() == 0 ? null : notional.divide(cumQty, PRICE_SCALE, RoundingMode.HALF_EVEN);
    }
}
