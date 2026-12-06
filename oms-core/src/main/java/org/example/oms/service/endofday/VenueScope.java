package org.example.oms.service.endofday;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.example.common.model.State;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.calendar.TradingCalendars;

/**
 * Which orders one venue's end of day touches (SPEC-0104), as the repository query to use: those that
 * name the venue; for the default venue, those that name no other configured venue (blank, default and
 * unconfigured venues: exactly the orders {@code VenueResolver} sends to the default); and when the
 * default is the only venue, every order, with the unscoped queries of before.
 *
 * @param venue  the venue's MIC
 * @param others for the default venue, the other configured venues; null for any other venue
 */
record VenueScope(String venue, Set<String> others) {

    static VenueScope of(TradingCalendars calendars, String venue) {
        String mic = calendars.venue(venue)
                .orElseThrow(() -> new IllegalArgumentException("Venue " + venue + " has no trading calendar"))
                .mic();
        return calendars.isDefault(mic) ? new VenueScope(mic, calendars.others()) : new VenueScope(mic, null);
    }

    private boolean everyOrder() {
        return others != null && others.isEmpty();
    }

    List<OrderRepository.DueOrder> due(OrderRepository orders, Collection<State> states, Instant t) {
        if (everyOrder()) {
            return orders.findDue(states, t);
        }
        return others == null ? orders.findDueAt(states, t, venue) : orders.findDueOutside(states, t, others);
    }

    List<String> unchangedSince(OrderRepository orders, Collection<State> states, Instant cutoff) {
        if (everyOrder()) {
            return orders.findIdsUnchangedSince(states, cutoff);
        }
        return others == null
                ? orders.findIdsUnchangedSinceAt(states, cutoff, venue)
                : orders.findIdsUnchangedSinceOutside(states, cutoff, others);
    }

    List<String> expiredBy(OrderRepository orders, Instant cutoff) {
        if (everyOrder()) {
            return orders.findIdsExpiredBy(cutoff);
        }
        return others == null ? orders.findIdsExpiredByAt(cutoff, venue) : orders.findIdsExpiredByOutside(cutoff, others);
    }
}
