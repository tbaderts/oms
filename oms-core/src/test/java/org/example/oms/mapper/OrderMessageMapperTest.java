package org.example.oms.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;

import org.example.common.model.NoticeSeverity;
import org.example.common.model.Order;
import org.example.common.model.OrderNotice;
import org.example.common.model.State;
import org.example.common.model.msg.OrderMessage;
import org.junit.jupiter.api.Test;

/** SPEC-0094 AC-6: the published order carries its notices, an empty list when it has none. */
class OrderMessageMapperTest {

    private final OrderMessageMapper mapper = new OrderMessageMapper();

    @Test
    void noticesEmptyWhenNone() {
        OrderMessage message = mapper.toOrderMessage(Order.builder().orderId("O-1").state(State.LIVE).build(), 1);

        assertNotNull(message.getNotices());
        assertTrue(message.getNotices().isEmpty());
    }

    @Test
    void noticesMapped() {
        Instant time = Instant.parse("2026-12-04T10:00:00.123Z");
        Order order = Order.builder().orderId("O-1").state(State.EXP)
                .notices(List.of(new OrderNotice("EXPIRY", NoticeSeverity.INFO, "DAY order expired at end of day", time)))
                .build();

        OrderMessage message = mapper.toOrderMessage(order, 3);

        assertEquals(1, message.getNotices().size());
        org.example.common.model.msg.OrderNotice notice = message.getNotices().get(0);
        assertEquals("EXPIRY", notice.getType());
        assertEquals(org.example.common.model.msg.NoticeSeverity.INFO, notice.getSeverity());
        assertEquals("DAY order expired at end of day", notice.getText());
        assertEquals(time, notice.getTime());
    }
}
