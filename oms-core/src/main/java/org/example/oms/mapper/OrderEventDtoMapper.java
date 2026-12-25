package org.example.oms.mapper;

import java.util.List;

import org.example.common.model.query.OrderEventDto;
import org.example.oms.model.CommandSource;
import org.example.oms.model.OrderEvent;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ValueMapping;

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
    @Mapping(target = "changes", source = "changes", qualifiedByName = "toJsonObject")
    // The whole row, not just its snapshot: decoding needs its schema version and version (SPEC-0111).
    @Mapping(target = "orderSnapshot", source = "orderEvent", qualifiedByName = "toSnapshotDto")
    OrderEventDto toOrderEventDto(OrderEvent orderEvent);

    List<OrderEventDto> toOrderEventDtos(List<OrderEvent> events);

    /** A redrive is a call, not a command, so no event has it as its source (SPEC-0146). */
    @ValueMapping(source = "REDRIVE", target = MappingConstants.THROW_EXCEPTION)
    OrderEventDto.SourceEnum toSource(CommandSource source);
}
