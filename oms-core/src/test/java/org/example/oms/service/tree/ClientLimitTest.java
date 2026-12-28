package org.example.oms.service.tree;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Set;

import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.PriceType;
import org.example.common.model.Side;
import org.junit.jupiter.api.Test;

/** SPEC-0178: which prices and order types the limit of a client order allows on its market orders. */
class ClientLimitTest {

    private static final Set<Side> BUYING = EnumSet.of(Side.BUY, Side.SUBSCRIBE);
    private static final Set<PriceType> NOT_COMPARED = EnumSet.of(PriceType.YIELD, PriceType.DISCOUNT, PriceType.SPREAD);

    private static Order client(OrdType ordType, String price, Side side, PriceType priceType) {
        return Order.builder().orderId("C-1").ordType(ordType).side(side).priceType(priceType)
                .price(price != null ? new BigDecimal(price) : null).build();
    }

    private static Order limit(Side side) {
        return client(OrdType.LIMIT, "170.00", side, PriceType.PER_UNIT);
    }

    /** AC-1, AC-2. */
    @Test
    void eachSideAndPriceType() {
        for (Side side : Side.values()) {
            for (PriceType priceType : PriceType.values()) {
                Order client = client(OrdType.LIMIT, "170.00", side, priceType);
                String what = side + " " + priceType;
                boolean compared = !NOT_COMPARED.contains(priceType);

                assertNull(ClientLimit.priceProblem(client, new BigDecimal("170")), what + " at the limit");
                assertEquals(compared && BUYING.contains(side),
                        ClientLimit.priceProblem(client, new BigDecimal("170.01")) != null, what + " above it");
                assertEquals(compared && !BUYING.contains(side),
                        ClientLimit.priceProblem(client, new BigDecimal("169.99")) != null, what + " below it");
            }
        }
    }

    @Test
    void theReasonNamesThePriceTheLimitAndTheClientOrder() {
        assertEquals("price 170.01 is beyond the limit 170 of client order C-1 (BUY: at most 170)",
                ClientLimit.priceProblem(limit(Side.BUY), new BigDecimal("170.0100")));
        assertEquals("price 169.99 is beyond the limit 170 of client order C-1 (SELL: at least 170)",
                ClientLimit.priceProblem(limit(Side.SELL), new BigDecimal("169.99")));
        assertEquals("a MARKET order has no limit, and client order C-1 has a limit of 170",
                ClientLimit.typeProblem(limit(Side.BUY), OrdType.MARKET));
    }

    /** Orders from before the price type was required have none: a plain price. */
    @Test
    void withoutAPriceTypeThePriceIsCompared() {
        assertNotNull(ClientLimit.priceProblem(client(OrdType.LIMIT, "170", Side.BUY, null), new BigDecimal("171")));
    }

    /** AC-5: also for a yield, a discount and a spread, since an order without a limit breaks any limit. */
    @Test
    void onlyATypeWithALimitWorksALimitOrder() {
        for (OrdType clientType : EnumSet.of(OrdType.LIMIT, OrdType.STOP_LIMIT)) {
            for (PriceType priceType : PriceType.values()) {
                Order client = client(clientType, "170", Side.BUY, priceType);
                for (OrdType placed : OrdType.values()) {
                    boolean allowed = placed == OrdType.LIMIT || placed == OrdType.STOP_LIMIT;
                    assertEquals(allowed, ClientLimit.typeProblem(client, placed) == null,
                            placed + " for " + clientType + " " + priceType);
                }
            }
        }
    }

    /** AC-6: the price of a STOP order is where it triggers, not a limit. */
    @Test
    void aClientOrderWithoutALimitAllowsEverything() {
        for (Order client : new Order[] {
                client(OrdType.MARKET, null, Side.BUY, PriceType.PER_UNIT),
                client(OrdType.STOP, "170", Side.BUY, PriceType.PER_UNIT),
                client(OrdType.MARKET_ON_CLOSE, null, Side.BUY, PriceType.PER_UNIT)}) {
            assertNull(ClientLimit.priceProblem(client, new BigDecimal("999")), client.getOrdType() + "");
            for (OrdType placed : OrdType.values()) {
                assertNull(ClientLimit.typeProblem(client, placed), placed + " for " + client.getOrdType());
            }
        }
    }
}
