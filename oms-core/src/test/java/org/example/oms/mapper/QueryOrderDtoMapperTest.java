package org.example.oms.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.example.common.model.NoticeSeverity;
import org.example.common.model.Order;
import org.example.common.model.OrderNotice;
import org.example.common.model.query.OrderDto;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

/** SPEC-0094 AC-6: the query API returns the order's notices, an empty list when it has none. */
class QueryOrderDtoMapperTest {

    private final QueryOrderDtoMapper mapper = Mappers.getMapper(QueryOrderDtoMapper.class);

    @Test
    void noticesEmptyWhenNone() {
        OrderDto dto = mapper.toOrderDto(Order.builder().orderId("O-1").build());

        assertNotNull(dto.getNotices());
        assertTrue(dto.getNotices().isEmpty());
    }

    @Test
    void noticesMapped() {
        Instant time = Instant.parse("2026-12-04T10:00:00Z");
        Order order = Order.builder().orderId("O-1")
                .notices(List.of(new OrderNotice("VENUE_REJECT", NoticeSeverity.ERROR, "Unknown symbol ZZZZ", time)))
                .build();

        OrderDto dto = mapper.toOrderDto(order);

        assertEquals(1, dto.getNotices().size());
        org.example.common.model.query.OrderNotice notice = dto.getNotices().get(0);
        assertEquals("VENUE_REJECT", notice.getType());
        assertEquals(org.example.common.model.query.NoticeSeverity.ERROR, notice.getSeverity());
        assertEquals("Unknown symbol ZZZZ", notice.getText());
        assertEquals(time.atOffset(ZoneOffset.UTC), notice.getTime());
    }
}
