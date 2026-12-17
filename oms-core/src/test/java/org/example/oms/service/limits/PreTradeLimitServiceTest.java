package org.example.oms.service.limits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.Side;
import org.example.oms.model.AccountLimit;
import org.example.oms.repository.AccountLimitRepository;
import org.example.oms.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;

/** SPEC-0103 AC-2, AC-3, AC-4, AC-5, AC-11: the check price, the notional and the locked exposure read. */
class PreTradeLimitServiceTest {

    final AccountLimitRepository accountLimits = mock(AccountLimitRepository.class);
    final OrderRepository orders = mock(OrderRepository.class);
    final ReferencePriceSource prices = mock(ReferencePriceSource.class);
    final jakarta.persistence.EntityManager entityManager = mock(jakarta.persistence.EntityManager.class);
    final PreTradeLimitService service = new PreTradeLimitService(
            accountLimits, orders, prices, new PreTradeLimitMetrics(new SimpleMeterRegistry()), entityManager);

    static Order.OrderBuilder<?, ?> order(OrdType ordType) {
        return Order.builder().account("A").symbol("AAPL").side(Side.BUY).ordType(ordType)
                .orderQty(new BigDecimal("1000"));
    }

    @Test
    void checkPriceUsesPriceForLimitAndStopLimitAndStopPxForStop() {
        assertEquals(ReferencePrice.quoted(new BigDecimal("100.01")),
                service.checkPrice(order(OrdType.LIMIT).price(new BigDecimal("100.01")).build()));
        assertEquals(ReferencePrice.quoted(new BigDecimal("101")),
                service.checkPrice(order(OrdType.STOP_LIMIT).price(new BigDecimal("101")).stopPx(new BigDecimal("99")).build()));
        assertEquals(ReferencePrice.quoted(new BigDecimal("100.00")),
                service.checkPrice(order(OrdType.STOP).stopPx(new BigDecimal("100.00")).build()));
        verifyNoInteractions(prices);
    }

    @Test
    void marketCheckPriceIsQuoteLast() {
        when(prices.lastPrice("AAPL")).thenReturn(ReferencePrice.quoted(new BigDecimal("50")));

        assertEquals(ReferencePrice.quoted(new BigDecimal("50")), service.checkPrice(order(OrdType.MARKET).build()));
        assertEquals(ReferencePrice.quoted(new BigDecimal("50")), service.checkPrice(order(OrdType.MARKET_ON_CLOSE).build()));
    }

    /**
     * SPEC-0138 AC-1, AC-3: a price fetched before the transaction is used, with no second call; a
     * price bound for another symbol is not.
     */
    @Test
    void checkPriceUsesThePrefetchedPrice() {
        when(prices.lastPrice("MSFT")).thenReturn(ReferencePrice.quoted(new BigDecimal("300")));

        try (var bound = PrefetchedReferencePrice.bind("AAPL", ReferencePrice.quoted(new BigDecimal("170")))) {
            assertEquals(ReferencePrice.quoted(new BigDecimal("170")), service.checkPrice(order(OrdType.MARKET).build()));
            assertEquals(ReferencePrice.quoted(new BigDecimal("300")), service.checkPrice(order(OrdType.MARKET).symbol("MSFT").build()));
        }

        verify(prices, never()).lastPrice("AAPL");
        assertEquals(java.util.Optional.empty(), PrefetchedReferencePrice.of("AAPL"), "closing the binding clears it");
    }

    /** A nested binding is undone to the outer one, not cleared. */
    @Test
    void nestedBindingRestoresTheOuterOne() {
        try (var outer = PrefetchedReferencePrice.bind("AAPL", ReferencePrice.quoted(new BigDecimal("170")))) {
            try (var inner = PrefetchedReferencePrice.bind("MSFT", ReferencePrice.quoted(new BigDecimal("300")))) {
                assertEquals(java.util.Optional.empty(), PrefetchedReferencePrice.of("AAPL"));
            }
            assertEquals(java.util.Optional.of(ReferencePrice.quoted(new BigDecimal("170"))), PrefetchedReferencePrice.of("AAPL"));
        }
        assertEquals(java.util.Optional.empty(), PrefetchedReferencePrice.of("AAPL"));
    }

    @Test
    void marketCheckPricePassesOnNoQuoteAndUnavailable() {
        when(prices.lastPrice("NOPE")).thenReturn(ReferencePrice.noQuote());
        when(prices.lastPrice("DOWN")).thenReturn(ReferencePrice.unavailable());

        assertEquals(ReferencePrice.noQuote(), service.checkPrice(order(OrdType.MARKET).symbol("NOPE").build()));
        assertEquals(ReferencePrice.unavailable(), service.checkPrice(order(OrdType.MARKET).symbol("DOWN").build()));
    }

    @Test
    void limitOrderNeverCallsReferencePriceSource() {
        service.checkPrice(order(OrdType.LIMIT).price(new BigDecimal("100")).build());
        service.notional(order(OrdType.LIMIT).price(new BigDecimal("100")).build(), new BigDecimal("100"));

        verifyNoInteractions(prices);
    }

    @Test
    void notionalIsExactWithoutRounding() {
        Order order = order(OrdType.LIMIT).orderQty(new BigDecimal("1000.12345678")).build();

        assertEquals(new BigDecimal("100024.6928721566651426"), service.notional(order, new BigDecimal("100.01234567")));
        assertEquals(0, new BigDecimal("100010").compareTo(
                service.notional(order(OrdType.LIMIT).build(), new BigDecimal("100.01"))));
    }

    @Test
    void openExposureLocksLimitRowBeforeSumming() {
        AccountLimit limit = AccountLimit.builder().account("A").maxOrderQty(BigDecimal.TEN)
                .maxOrderNotional(BigDecimal.TEN).maxOpenExposure(new BigDecimal("150000")).currency("USD").build();
        when(accountLimits.findLockedByAccount("A")).thenReturn(Optional.of(limit));
        when(orders.sumOpenExposure("A")).thenReturn(new BigDecimal("40000"));

        PreTradeLimitService.Exposure exposure = service.openExposure("A");

        InOrder inOrder = inOrder(accountLimits, entityManager, orders);
        inOrder.verify(accountLimits).findLockedByAccount("A");
        // the limit is re-read under the lock: rule 1 already loaded it, unlocked, into the persistence context
        inOrder.verify(entityManager).refresh(limit);
        inOrder.verify(orders).sumOpenExposure("A");
        assertEquals(new BigDecimal("40000"), exposure.open());
        assertEquals(Optional.of(limit), exposure.limit());
    }

    @Test
    void limitsForReadsTheAccountRow() {
        when(accountLimits.findById("A")).thenReturn(Optional.empty());

        assertEquals(Optional.empty(), service.limitsFor("A"));
        verify(accountLimits).findById("A");
    }

    /** SPEC-0116 AC-4: the lock read and the exposure sum are each a span and a timer of their own. */
    @Test
    void openExposureRecordsLockAndSumObservations() {
        List<String> events = new ArrayList<>();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            public void onStart(Observation.Context context) {
                events.add("start " + context.getName() + " / " + context.getContextualName());
            }

            @Override
            public void onError(Observation.Context context) {
                events.add("error " + context.getName() + " " + context.getError().getMessage());
            }

            @Override
            public void onStop(Observation.Context context) {
                events.add("stop " + context.getName());
            }

            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }
        });
        PreTradeLimitService observed = new PreTradeLimitService(accountLimits, orders, prices,
                new PreTradeLimitMetrics(new SimpleMeterRegistry()), entityManager, registry);
        AccountLimit limit = AccountLimit.builder().account("A").maxOrderQty(BigDecimal.TEN)
                .maxOrderNotional(BigDecimal.TEN).maxOpenExposure(BigDecimal.TEN).currency("USD").build();
        when(accountLimits.findLockedByAccount("A")).thenAnswer(i -> {
            events.add("lock read");
            return Optional.of(limit);
        });
        when(orders.sumOpenExposure("A")).thenAnswer(i -> {
            events.add("sum");
            return new BigDecimal("5");
        });
        doAnswer(i -> events.add("refresh")).when(entityManager).refresh(limit);

        PreTradeLimitService.Exposure exposure = observed.openExposure("A");

        assertEquals(new BigDecimal("5"), exposure.open());
        assertEquals(List.of(
                "start oms.limits.account-lock / limits account-lock", "lock read", "refresh", "stop oms.limits.account-lock",
                "start oms.limits.open-exposure / limits open-exposure", "sum", "stop oms.limits.open-exposure"),
                events);
        verify(entityManager).refresh(limit);
    }

    @Test
    void openExposureSumFailureIsRecordedAndRethrown() {
        List<String> errors = new ArrayList<>();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            public void onError(Observation.Context context) {
                errors.add(context.getName() + ": " + context.getError().getMessage());
            }

            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }
        });
        PreTradeLimitService observed = new PreTradeLimitService(accountLimits, orders, prices,
                new PreTradeLimitMetrics(new SimpleMeterRegistry()), entityManager, registry);
        when(accountLimits.findLockedByAccount("A")).thenReturn(Optional.empty());
        IllegalStateException failure = new IllegalStateException("db down");
        when(orders.sumOpenExposure("A")).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> observed.openExposure("A"));

        assertSame(failure, thrown);
        assertEquals(List.of("oms.limits.open-exposure: db down"), errors);
    }
}
