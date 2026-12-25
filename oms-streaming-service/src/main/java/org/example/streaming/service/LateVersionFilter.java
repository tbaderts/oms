package org.example.streaming.service;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Remembers the highest version of each order that was sent to the subscribers, so that a late or
 * redelivered message is not shown after a newer one (SPEC-0149).
 *
 * <p>Kept in memory and bounded: the orders used longest ago are forgotten first, and all of them at a
 * restart. The first message of a forgotten order passes; a subscriber's snapshot still judges it.
 */
@Component
public class LateVersionFilter {

    private final Map<String, Long> latest;

    public LateVersionFilter(@Value("${streaming.late-version-filter.max-orders:100000}") int maxOrders) {
        if (maxOrders < 1) {
            throw new IllegalArgumentException("streaming.late-version-filter.max-orders must be positive, not " + maxOrders);
        }
        this.latest = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                return size() > maxOrders;
            }
        };
    }

    /** Whether this version is newer than every one seen of the order, which it then becomes. True without an id or a version. */
    public synchronized boolean isNew(String orderId, Long version) {
        if (orderId == null || version == null) {
            return true;
        }
        Long seen = latest.get(orderId);
        if (seen != null && version <= seen) {
            return false;
        }
        latest.put(orderId, version);
        return true;
    }
}
