package org.omslab.core.mapper;

import java.util.List;

import org.omslab.common.model.query.CommandLogEntryDto;
import org.omslab.core.model.CommandLogEntry;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/**
 * Maps command-log rows to the generated query DTO (SPEC-0046). Source and outcome are mapped by
 * name: a value missing from the contract's enums fails compilation here. Timestamps are UTC, as
 * {@link QueryOrderDtoMapper} renders every other one.
 */
@Mapper(
        componentModel = "spring",
        uses = {QueryOrderDtoMapper.class, CommandJsonConverter.class},
        injectionStrategy = InjectionStrategy.CONSTRUCTOR)
public interface CommandLogEntryDtoMapper {

    @Mapping(target = "receivedAt", source = "receivedAt", qualifiedByName = "toOffsetDateTime")
    @Mapping(target = "payload", source = "payload", qualifiedByName = "toJsonObject")
    CommandLogEntryDto toDto(CommandLogEntry entry);

    List<CommandLogEntryDto> toDtos(List<CommandLogEntry> entries);
}
