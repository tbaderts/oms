package org.omslab.price.api;

import org.omslab.common.api.ReferenceDataApi;
import org.omslab.common.model.marketdata.InstrumentListing;
import org.omslab.price.service.PriceService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;

/**
 * The whole instrument listing (SPEC-0182, tag ReferenceData of {@code oms-marketdata-api.yml}) for
 * oms-core's instrument sync. A 404 while no listing was downloaded: the seed must not be taken for one.
 */
@RestController
@RequiredArgsConstructor
public class ReferenceDataController implements ReferenceDataApi {

    private final PriceService service;

    @Override
    public ResponseEntity<InstrumentListing> getInstrumentListing() {
        return service.listing()
                .map(ResponseEntity::ok)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No instrument listing downloaded"));
    }
}
