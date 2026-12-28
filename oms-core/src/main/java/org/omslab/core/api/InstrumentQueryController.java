package org.omslab.core.api;

import java.util.List;

import org.omslab.common.api.InstrumentsApi;
import org.omslab.common.model.query.InstrumentDto;
import org.omslab.core.mapper.InstrumentDtoMapper;
import org.omslab.core.service.ReferenceDataService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

/**
 * {@code /instruments} of the query API (SPEC-0123): which of the given symbols a new order may
 * name, that is the active rows of the instrument reference data. No profile: the read-only query
 * service serves it too. Not entitlement-filtered, as instruments are not account data.
 */
@RestController
@RequestMapping("/api/query")
@RequiredArgsConstructor
public class InstrumentQueryController implements InstrumentsApi {

    private final ReferenceDataService referenceData;
    private final InstrumentDtoMapper mapper;

    @Override
    public ResponseEntity<List<InstrumentDto>> getInstruments(List<String> symbols) {
        return ResponseEntity.ok(mapper.toInstrumentDtos(referenceData.activeInstruments(symbols)));
    }
}
