package org.example.oms.service.lifecycle;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Set;

import org.example.common.model.OrdType;

/**
 * What a replace request asks for (SPEC-0023): a new order quantity and/or price, each null when it
 * does not change. Carried in the lifecycle context under {@link #KEY}.
 */
public record ReplaceValues(BigDecimal orderQty, BigDecimal price) {

    /** Context key. */
    public static final String KEY = "replaceValues";

    private static final Set<OrdType> PRICED = EnumSet.of(OrdType.LIMIT, OrdType.STOP_LIMIT);

    /** Whether an order of this type carries a price that a replace can change (D13); unknown counts as priced. */
    public static boolean isPriced(OrdType ordType) {
        return ordType == null || PRICED.contains(ordType);
    }
}
