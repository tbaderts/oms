package org.example.oms.service.tree;

import java.math.BigDecimal;

import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.PriceType;
import org.example.common.model.Side;
import org.example.oms.service.lifecycle.ReplaceValues;

/**
 * The limit that a client order puts on its market orders (SPEC-0178): none may go to the market at a price that is
 * worse for the client, or without a limit at all.
 */
public final class ClientLimit {

    private ClientLimit() {
    }

    /**
     * Why this price may not go to the market for the client order, or null. A yield, a discount and a spread are not
     * compared: a higher number is not a higher price there.
     */
    public static String priceProblem(Order client, BigDecimal price) {
        if (price == null || !hasLimit(client) || !isComparable(client.getPriceType())) {
            return null;
        }
        boolean atMost = isBuying(client.getSide());
        int cmp = price.compareTo(client.getPrice());
        if (atMost ? cmp <= 0 : cmp >= 0) {
            return null;
        }
        return "price " + plain(price) + " is beyond the limit " + plain(client.getPrice()) + " of client order "
                + client.getOrderId() + " (" + client.getSide() + ": " + (atMost ? "at most " : "at least ")
                + plain(client.getPrice()) + ")";
    }

    /** Why a market order of this type may not work the client order, or null. */
    public static String typeProblem(Order client, OrdType ordType) {
        if (!hasLimit(client) || ReplaceValues.isPriced(ordType)) {
            return null;
        }
        return "a " + ordType + " order has no limit, and client order " + client.getOrderId() + " has a limit of "
                + plain(client.getPrice());
    }

    private static boolean hasLimit(Order client) {
        return ReplaceValues.isPriced(client.getOrdType()) && client.getPrice() != null;
    }

    // No default in either switch: a new side or price type does not compile until it is decided here.

    private static boolean isBuying(Side side) {
        return switch (side) {
            case BUY, SUBSCRIBE -> true;
            case SELL, SELL_SHORT, REDEEM -> false;
        };
    }

    private static boolean isComparable(PriceType priceType) {
        if (priceType == null) {
            return true;
        }
        return switch (priceType) {
            case PERCENTAGE, PER_UNIT, FIXED_AMOUNT, PREMIUM -> true;
            case DISCOUNT, SPREAD, YIELD -> false;
        };
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
