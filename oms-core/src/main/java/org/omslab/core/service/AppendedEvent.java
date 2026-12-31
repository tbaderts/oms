package org.omslab.core.service;

/**
 * An event as {@link OrderEventAppender} recorded it (SPEC-0190).
 *
 * @param eventId the id of its {@code order_events} row, which every message it causes carries
 * @param orderVersion the order's version after it
 */
public record AppendedEvent(long eventId, long orderVersion) {

    /** The context key under which a pipeline passes on the event its command appended. */
    public static final String KEY = "appendedEvent";
}
