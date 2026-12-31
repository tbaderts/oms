package org.omslab.core.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;

import org.omslab.common.model.NoticeSeverity;
import org.omslab.common.model.Order;
import org.omslab.common.model.OrderNotice;
import org.omslab.common.model.State;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.core.service.AppendedEvent;
import org.junit.jupiter.api.Test;

/** SPEC-0094 AC-6: the published order carries its notices, an empty list when it has none. */
class OrderMessageMapperTest {

    private final OrderMessageMapper mapper = new OrderMessageMapper();

    @Test
    void noticesEmptyWhenNone() {
        OrderMessage message = mapper.toOrderMessage(Order.builder().orderId("O-1").state(State.LIVE).build(), new AppendedEvent(901L, 1L));

        assertNotNull(message.getNotices());
        assertTrue(message.getNotices().isEmpty());
    }

    @Test
    void noticesMapped() {
        Instant time = Instant.parse("2026-12-04T10:00:00.123Z");
        Order order = Order.builder().orderId("O-1").state(State.EXP)
                .notices(List.of(new OrderNotice("EXPIRY", NoticeSeverity.INFO, "DAY order expired at end of day", time)))
                .build();

        OrderMessage message = mapper.toOrderMessage(order, new AppendedEvent(903L, 3L));

        assertEquals(1, message.getNotices().size());
        org.omslab.common.model.msg.OrderNotice notice = message.getNotices().get(0);
        assertEquals("EXPIRY", notice.getType());
        assertEquals(org.omslab.common.model.msg.NoticeSeverity.INFO, notice.getSeverity());
        assertEquals("DAY order expired at end of day", notice.getText());
        assertEquals(time, notice.getTime());
    }
}
