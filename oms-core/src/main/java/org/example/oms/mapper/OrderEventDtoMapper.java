package org.example.oms.mapper;

import java.util.List;

import org.example.common.model.query.OrderEventDto;
import org.example.oms.model.OrderEvent;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/**
 * Maps event-log entries to the generated query DTO (SPEC-0035). The snapshot is decoded through
 * the upcasting codec and mapped by {@link OrderSnapshotDtoConverter} (SPEC-0111), so it has the same
 * shape as a search result; timestamps reuse {@link QueryOrderDtoMapper}; the command
 * goes through {@link CommandJsonConverter} so it keeps its {@code type}. The event kind
 * is mapped by name: an {@code Event} value missing from the contract's {@code OrderEventType} fails
 * compilation here.
 */
@Mapper(
        componentModel = "spring",
        uses = {QueryOrderDtoMapper.class, CommandJsonConverter.class, OrderSnapshotDtoConverter.class},
        injectionStrategy = InjectionStrategy.CONSTRUCTOR)
public interface OrderEventDtoMapper {

    @Mapping(target = "transaction", source = "transaction", qualifiedByName = "toTransaction")
    @Mapping(target = "changes", source = "changes", qualifiedByName = "toChanges")
    // The whole row, not just its snapshot: decoding needs its schema version and version (SPEC-0111).
    @Mapping(target = "orderSnapshot", source = "orderEvent", qualifiedByName = "toSnapshotDto")
    OrderEventDto toOrderEventDto(OrderEvent orderEvent);

    List<OrderEventDto> toOrderEventDtos(List<OrderEvent> events);
}
