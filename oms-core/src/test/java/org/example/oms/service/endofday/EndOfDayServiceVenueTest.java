package org.example.oms.service.endofday;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.example.common.model.TimeInForce;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.calendar.TradingCalendarProperties;
import org.example.oms.service.calendar.TradingCalendars;
import org.example.oms.service.calendar.VenueResolver;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0104 AC-4: each venue's end of day expires and closes only that venue's orders, counted per venue. */
class EndOfDayServiceVenueTest {

    private static final Instant CUTOFF = Instant.parse("2026-12-02T16:30:00Z");

    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final CommandDispatcher dispatcher = mock(CommandDispatcher.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    {
        when(dispatcher.dispatch(any(), any())).thenReturn(new CommandDispatch.Applied("ORD", "ORD", 2L, "applied", false));
    }

    private static TradingCalendars xnasAndXswx() {
        var xnas = new TradingCalendarProperties.Venue("America/New_York", "17:00", null, null, null, null);
        var xswx = new TradingCalendarProperties.Venue("Europe/Zurich", "17:30", null, null, null, null);
        return TradingCalendars.from(new TradingCalendarProperties("XNAS", Map.of("XNAS", xnas, "XSWX", xswx)), "17:00", "UTC");
    }

    private EndOfDayService endOfDay(TradingCalendars calendars, OrderExpiryService expiry) {
        return new EndOfDayService(orderRepository, expiry, dispatcher, registry, calendars);
    }

    private OrderExpiryService expiry(TradingCalendars calendars) {
        return new OrderExpiryService(orderRepository, dispatcher, registry, calendars, new VenueResolver(calendars, registry));
    }

    private double count(String name, String step, String venue) {
        var counter = registry.find(name).tag("step", step).tag("venue", venue).counter();
        return counter == null ? 0.0 : counter.count();
    }

    @Test
    void runForANamedVenueUsesScopedQueries() {
        TradingCalendars calendars = xnasAndXswx();
        OrderExpiryService expiry = expiry(calendars);
        EndOfDayService service = endOfDay(calendars, expiry);
        when(orderRepository.findDueAt(anyCollection(), eq(CUTOFF), eq("XSWX")))
                .thenReturn(List.of(new OrderRepository.DueOrder("SWX-DAY", TimeInForce.DAY, CUTOFF, "XSWX", null)));
        when(orderRepository.findIdsUnchangedSinceAt(anyCollection(), eq(CUTOFF), eq("XSWX"))).thenReturn(List.of("SWX-FILLED"));

        EndOfDayService.EndOfDayResult result = service.run("XSWX", CUTOFF);

        assertEquals(1, result.expired());
        assertEquals(2, result.closed(), "the filled one and the just-expired one");
        verify(orderRepository).findIdsExpiredByAt(CUTOFF, "XSWX");
        verify(orderRepository, never()).findDue(any(), any());
        verify(orderRepository, never()).findDueOutside(any(), any(), any());
        verify(orderRepository, never()).findIdsUnchangedSince(any(), any());
        assertEquals(1.0, count("oms.end-of-day.orders", "expire", "XSWX"));
        assertEquals(2.0, count("oms.end-of-day.orders", "close", "XSWX"));
        assertEquals(0.0, count("oms.end-of-day.orders", "close", "XNAS"));
    }

    @Test
    void defaultVenueRunExcludesOtherVenues() {
        TradingCalendars calendars = xnasAndXswx();
        OrderExpiryService expiry = expiry(calendars);
        EndOfDayService service = endOfDay(calendars, expiry);
        when(orderRepository.findDueOutside(anyCollection(), eq(CUTOFF), eq(Set.of("XSWX"))))
                .thenReturn(List.of(new OrderRepository.DueOrder("NAS-DAY", TimeInForce.DAY, CUTOFF)));

        EndOfDayService.EndOfDayResult result = service.run(CUTOFF);

        assertEquals(1, result.expired());
        verify(orderRepository).findIdsUnchangedSinceOutside(anyCollection(), eq(CUTOFF), eq(Set.of("XSWX")));
        verify(orderRepository).findIdsExpiredByOutside(CUTOFF, Set.of("XSWX"));
        verify(orderRepository, never()).findDue(any(), any());
        verify(orderRepository, never()).findDueAt(any(), any(), any());
        assertEquals(1.0, count("oms.end-of-day.orders", "expire", "XNAS"));
        assertEquals(0.0, count("oms.end-of-day.orders", "expire", "XSWX"));
    }

    @Test
    void singleVenueUsesUnscopedQueries() {
        TradingCalendars calendars = TradingCalendars.everyDay("XNAS", java.time.LocalTime.of(17, 0),
                java.time.ZoneId.of("America/New_York"));
        OrderExpiryService expiry = expiry(calendars);
        EndOfDayService service = endOfDay(calendars, expiry);

        service.run(CUTOFF);

        verify(orderRepository).findDue(anyCollection(), eq(CUTOFF));
        verify(orderRepository).findIdsUnchangedSince(anyCollection(), eq(CUTOFF));
        verify(orderRepository).findIdsExpiredBy(CUTOFF);
        verify(orderRepository, never()).findDueOutside(any(), any(), any());
    }

    @Test
    void pollTagsEachOrderWithItsVenueAndEveryVenueIsPreRegistered() {
        TradingCalendars calendars = xnasAndXswx();
        OrderExpiryService expiry = expiry(calendars);
        EndOfDayService service = endOfDay(calendars, expiry);
        expiry.registerMeters();
        service.registerMeters();
        for (String venue : new String[] {"XNAS", "XSWX"}) {
            for (String step : new String[] {"expire", "close"}) {
                org.junit.jupiter.api.Assertions.assertNotNull(registry.find("oms.end-of-day.orders").tag("step", step).tag("venue", venue).counter());
                org.junit.jupiter.api.Assertions.assertNotNull(registry.find("oms.end-of-day.failures").tag("step", step).tag("venue", venue).counter());
                assertEquals(0.0, count("oms.end-of-day.orders", step, venue));
                assertEquals(0.0, count("oms.end-of-day.failures", step, venue));
            }
        }
        when(orderRepository.findDue(anyCollection(), eq(CUTOFF))).thenReturn(List.of(
                new OrderRepository.DueOrder("A", TimeInForce.DAY, CUTOFF, null, "xswx"),
                new OrderRepository.DueOrder("B", TimeInForce.DAY, CUTOFF, "XLON", null)));

        assertEquals(2, expiry.expireDue(CUTOFF));

        assertEquals(1.0, count("oms.end-of-day.orders", "expire", "XSWX"));
        assertEquals(1.0, count("oms.end-of-day.orders", "expire", "XNAS"), "an unknown venue counts as the default");
    }
}
