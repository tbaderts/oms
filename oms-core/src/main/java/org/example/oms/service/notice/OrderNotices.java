package org.example.oms.service.notice;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.example.common.model.NoticeSeverity;
import org.example.common.model.OrderNotice;

/**
 * The order's notices (SPEC-0094): what the OMS records about an order, oldest first. Notices are
 * only ever appended; a later request never clears them, so the order keeps its history. The type is
 * a free code; these are the ones the OMS writes.
 */
public final class OrderNotices {

    /** The order expired: by the OMS's expiry poll, at end of day, or reported by the venue. */
    public static final String EXPIRY = "EXPIRY";
    /** The venue refused the order. */
    public static final String VENUE_REJECT = "VENUE_REJECT";
    /** A cancel request was refused, by the venue or, for a client order, by the OMS. */
    public static final String CANCEL_REJECT = "CANCEL_REJECT";
    /** A replace request was refused, by the venue or, for a client order, by the OMS. */
    public static final String REPLACE_REJECT = "REPLACE_REJECT";

    /** At most this many per order: the oldest go first. Only a runaway writer would reach it. */
    public static final int MAX_NOTICES = 50;
    /** Text width, the same as {@code rejectReason}. */
    public static final int MAX_TEXT_LENGTH = 255;

    private OrderNotices() {
    }

    /**
     * A new, unmodifiable list: {@code current} plus the notice, its text cut to
     * {@link #MAX_TEXT_LENGTH}, the oldest dropped beyond {@link #MAX_NOTICES}. {@code current} is
     * never changed, since builder copies of an order share it.
     */
    public static List<OrderNotice> append(
            List<OrderNotice> current, String type, NoticeSeverity severity, String text, Instant time) {
        List<OrderNotice> next = new ArrayList<>(orEmpty(current));
        next.add(new OrderNotice(type, severity, truncate(text), time));
        int excess = next.size() - MAX_NOTICES;
        return Collections.unmodifiableList(excess > 0 ? next.subList(excess, next.size()) : next);
    }

    /** The notices, or an empty list when the order has none. */
    public static List<OrderNotice> orEmpty(List<OrderNotice> notices) {
        return notices != null ? notices : List.of();
    }

    private static String truncate(String text) {
        return text.length() <= MAX_TEXT_LENGTH ? text : text.substring(0, MAX_TEXT_LENGTH);
    }
}
