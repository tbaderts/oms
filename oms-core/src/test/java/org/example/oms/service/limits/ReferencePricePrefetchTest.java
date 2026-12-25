package org.example.oms.service.limits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;

import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.Order;
import org.example.common.model.cmd.OrderCancelRequestCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.oms.service.command.BeforeTransaction;
import org.junit.jupiter.api.Test;

/**
 * SPEC-0138 AC-1, AC-2, AC-3: the reference price of an unpriced create is fetched before the
 * command's transaction and bound to the thread for its duration; no other command asks for a price.
 */
class ReferencePricePrefetchTest {

    private final ReferencePriceSource prices = mock(ReferencePriceSource.class);
    private final ReferencePricePrefetch prefetch = new ReferencePricePrefetch(prices);

    private static OrderCreateCmd create(OrdType ordType, String symbol) {
        Order order = new Order();
        order.setOrdType(ordType);
        order.setSymbol(symbol);
        OrderCreateCmd command = new OrderCreateCmd();
        command.setOrder(order);
        return command;
    }

    @Test
    void marketCreateFetchesItsPriceOnceAndBindsItForTheScope() {
        ReferencePrice quote = ReferencePrice.quoted(new BigDecimal("170"));
        when(prices.lastPrice("AAPL")).thenReturn(quote);

        try (BeforeTransaction.Scope scope = prefetch.prepare(create(OrdType.MARKET, "AAPL"))) {
            assertEquals(Optional.of(quote), PrefetchedReferencePrice.of("AAPL"));
        }

        verify(prices).lastPrice("AAPL");
        assertEquals(Optional.empty(), PrefetchedReferencePrice.of("AAPL"), "cleared when the scope closes");
    }

    @Test
    void marketOnCloseCreateFetchesToo() {
        when(prices.lastPrice("AAPL")).thenReturn(ReferencePrice.unavailable());

        try (BeforeTransaction.Scope scope = prefetch.prepare(create(OrdType.MARKET_ON_CLOSE, "AAPL"))) {
            assertEquals(Optional.of(ReferencePrice.unavailable()), PrefetchedReferencePrice.of("AAPL"),
                    "an unavailable answer is bound too: the rule refuses it without asking again");
        }
    }

    /** D8: an exception from the price source is bound as unavailable, so the rule refuses the create. */
    @Test
    void anExceptionIsAnUnavailablePrice() {
        when(prices.lastPrice("AAPL")).thenThrow(new IllegalStateException("bug"));

        try (BeforeTransaction.Scope scope = prefetch.prepare(create(OrdType.MARKET, "AAPL"))) {
            assertEquals(Optional.of(ReferencePrice.unavailable()), PrefetchedReferencePrice.of("AAPL"));
        }
    }

    @Test
    void pricedCreatesAndOtherCommandsFetchNothing() {
        for (OrdType priced : new OrdType[] {OrdType.LIMIT, OrdType.STOP, OrdType.STOP_LIMIT}) {
            prefetch.prepare(create(priced, "AAPL")).close();
        }
        prefetch.prepare(create(OrdType.MARKET, null)).close();
        prefetch.prepare(create(null, "AAPL")).close();
        prefetch.prepare(new OrderCreateCmd()).close();
        prefetch.prepare(new OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("CMD-1").orderId("ORD-1")).close();

        verifyNoInteractions(prices);
        assertTrue(PrefetchedReferencePrice.of("AAPL").isEmpty());
    }
}
