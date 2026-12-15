package org.example.oms.mapper;

import java.util.List;

import org.example.common.model.query.InstrumentDto;
import org.example.oms.model.Instrument;
import org.mapstruct.Mapper;

/** Maps instrument reference data to the generated query DTO (SPEC-0123): symbol and name. */
@Mapper(componentModel = "spring")
public interface InstrumentDtoMapper {

    InstrumentDto toInstrumentDto(Instrument instrument);

    List<InstrumentDto> toInstrumentDtos(List<Instrument> instruments);
}
