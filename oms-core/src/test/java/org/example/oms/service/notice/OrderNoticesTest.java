package org.example.oms.service.notice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.example.common.model.NoticeSeverity;
import org.example.common.model.OrderNotice;
import org.junit.jupiter.api.Test;

/** SPEC-0094: appending a notice copies, truncates the text and caps the list (AC-7). */
class OrderNoticesTest {

    private static final Instant T = Instant.parse("2026-12-04T10:00:00Z");

    @Test
    void appendsToNull() {
        List<OrderNotice> notices = OrderNotices.append(null, OrderNotices.EXPIRY, NoticeSeverity.INFO, "expired", T);
        assertEquals(List.of(new OrderNotice(OrderNotices.EXPIRY, NoticeSeverity.INFO, "expired", T)), notices);
    }

    @Test
    void appendCopies() {
        List<OrderNotice> current = new ArrayList<>(
                List.of(new OrderNotice(OrderNotices.CANCEL_REJECT, NoticeSeverity.WARNING, "first", T)));
        List<OrderNotice> next = OrderNotices.append(current, OrderNotices.CANCEL_REJECT, NoticeSeverity.WARNING, "second", T);
        assertNotSame(current, next);
        assertEquals(1, current.size(), "the input list is not mutated");
        assertEquals(List.of("first", "second"), next.stream().map(OrderNotice::text).toList());
        assertThrows(UnsupportedOperationException.class, () -> next.add(next.get(0)), "the result is unmodifiable");
    }

    @Test
    void truncatesTo255() {
        String text = "x".repeat(300);
        OrderNotice notice = OrderNotices.append(null, OrderNotices.VENUE_REJECT, NoticeSeverity.ERROR, text, T).get(0);
        assertEquals(255, notice.text().length());
    }

    @Test
    void capsAtFiftyDroppingOldest() {
        List<OrderNotice> notices = null;
        for (int i = 0; i < 51; i++) {
            notices = OrderNotices.append(notices, OrderNotices.CANCEL_REJECT, NoticeSeverity.WARNING, "n" + i, T);
        }
        assertEquals(OrderNotices.MAX_NOTICES, notices.size());
        assertEquals("n1", notices.get(0).text(), "the oldest was dropped");
        assertEquals("n50", notices.get(49).text());
    }

    @Test
    void orEmpty() {
        assertTrue(OrderNotices.orEmpty(null).isEmpty());
    }
}
