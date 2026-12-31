package org.omslab.core.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.common.model.query.OrderEventDto;
import org.omslab.common.model.query.OrderEventType;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.model.OrderSnapshots;
import org.omslab.core.service.eventlog.OrderSnapshotCodec;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0035: the contracted event-log entry carries every field of the stored event except the
 * database id, and the contract's event kinds are exactly oms-core's.
 */
class OrderEventDtoMapperTest {

    private final OrderEventDtoMapper mapper =
            new OrderEventDtoMapperImpl(
                    Mappers.getMapper(QueryOrderDtoMapper.class),
                    new CommandJsonConverter(JsonMapper.builder().build()),
                    new OrderSnapshotDtoConverter(new OrderSnapshotCodec(), Mappers.getMapper(QueryOrderDtoMapper.class)));

    @Test
    void eventKindsMatchContract() {
        assertEquals(
                Arrays.stream(Event.values()).map(Enum::name).toList(),
                Arrays.stream(OrderEventType.values()).map(Enum::name).toList());
    }

    @Test
    void mapsEveryField() {
        Instant recorded = Instant.parse("2026-10-31T09:30:00Z");
        OrderAcceptCmd command = new OrderAcceptCmd().type("OrderAcceptCmd").commandId("CMD-1").orderId("ORD-1");
        OrderEvent event = OrderEvent.builder()
                .id(99L)
                .orderId("ORD-1")
                .version(2)
                .event(Event.ACK)
                .command(command)
                .commandId("CMD-2")
                .resultingState(State.LIVE)
                .orderSnapshot(OrderSnapshots.json(Order.builder().orderId("ORD-1").state(State.LIVE).version(2).build()))
                .schemaVersion(1)
                .timeStamp(recorded)
                .build();

        List<OrderEventDto> dtos = mapper.toOrderEventDtos(List.of(event));

        assertEquals(1, dtos.size());
        OrderEventDto dto = dtos.get(0);
        assertEquals("ORD-1", dto.getOrderId());
        assertEquals(99L, dto.getEventId(), "the id of the order_events row");
        assertEquals(2L, dto.getVersion());
        assertEquals(OrderEventType.ACK, dto.getEvent());
        assertEquals("CMD-2", dto.getCommandId());
        assertEquals(org.omslab.common.model.query.State.LIVE, dto.getResultingState());
        assertEquals(recorded.atOffset(ZoneOffset.UTC), dto.getTimeStamp());
        Map<?, ?> storedCommand = (Map<?, ?>) dto.getCommand();
        assertEquals("OrderAcceptCmd", storedCommand.get("type"));
        assertEquals("ORD-1", storedCommand.get("orderId"));
        assertEquals("ORD-1", dto.getOrderSnapshot().getOrderId());
        assertEquals(org.omslab.common.model.query.State.LIVE, dto.getOrderSnapshot().getState());
        assertEquals(2L, dto.getOrderSnapshot().getVersion());
    }
}
