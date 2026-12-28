package org.omslab.core.mapper;

import org.omslab.common.model.query.OrderDto;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.service.eventlog.OrderSnapshotCodec;
import org.mapstruct.Named;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Turns an event's stored snapshot into the {@code orderSnapshot} of an event-log entry (SPEC-0111):
 * decoded through the upcasting codec at the row's schema version, then mapped like a search result
 * by {@link QueryOrderDtoMapper}. A row of a newer schema version is refused, never mapped partially.
 */
@Component
@RequiredArgsConstructor
public class OrderSnapshotDtoConverter {

    private final OrderSnapshotCodec snapshotCodec;
    private final QueryOrderDtoMapper queryOrderDtoMapper;

    @Named("toSnapshotDto")
    public OrderDto toSnapshotDto(OrderEvent event) {
        return event == null ? null : queryOrderDtoMapper.toOrderDto(snapshotCodec.decode(event));
    }
}
