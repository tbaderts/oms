package org.omslab.core.service.instrument;

import java.util.Optional;

import org.omslab.common.model.marketdata.InstrumentListing;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Reads the price service's whole instrument listing (SPEC-0182):
 * {@code GET /api/market-data/instruments/listing}, as the generated {@link InstrumentListing}.
 *
 * <p>A 404 means that the price service has only its seed. Everything else that is not a complete
 * listing is an {@link InstrumentListingUnavailableException}. No retry: the next sync is the retry.
 */
public class InstrumentListingClient {

    private final RestClient restClient;

    /** @param restClient a client with the base URL and the connect and read timeouts already set */
    public InstrumentListingClient(RestClient restClient) {
        this.restClient = restClient;
    }

    /** The listing downloaded last; empty when the price service has never downloaded one. */
    public Optional<InstrumentListing> fetch() {
        InstrumentListing listing;
        try {
            listing = restClient.get()
                    .uri("/api/market-data/instruments/listing")
                    .retrieve()
                    .body(InstrumentListing.class);
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().isSameCodeAs(HttpStatus.NOT_FOUND)) {
                return Optional.empty();
            }
            throw unavailable(e);
        } catch (RestClientException | IllegalArgumentException e) {
            throw unavailable(e);
        }
        if (listing == null || listing.getDownloadedAt() == null || listing.getInstruments() == null) {
            throw new InstrumentListingUnavailableException("the answer is not a complete listing", null);
        }
        return Optional.of(listing);
    }

    private static InstrumentListingUnavailableException unavailable(RuntimeException e) {
        return new InstrumentListingUnavailableException(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
    }
}
