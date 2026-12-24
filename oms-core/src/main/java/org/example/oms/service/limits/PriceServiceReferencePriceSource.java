package org.example.oms.service.limits;

import org.example.common.model.marketdata.Quote;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import lombok.extern.slf4j.Slf4j;

/**
 * oms-core's client of the price service (SPEC-0103): {@code GET /api/market-data/quotes/{symbol}},
 * read as the generated {@link Quote}, whose last price, live or an end-of-day close, values a MARKET
 * order. Mirrors the exchange simulator's {@code PriceServiceQuoteClient}.
 *
 * <p>A 404, or a quote without a positive last, is "no quote". No connection, a timeout, any other
 * error status or an answer that cannot be read make the price service unavailable, logged at WARN.
 * Both refuse the order (fail closed); there is no retry and no cache here.
 */
@Slf4j
public class PriceServiceReferencePriceSource implements ReferencePriceSource {

    private final RestClient restClient;

    /** @param restClient a client with the base URL and the connect and read timeouts already set */
    public PriceServiceReferencePriceSource(RestClient restClient) {
        this.restClient = restClient;
    }

    @Override
    public ReferencePrice lastPrice(String symbol) {
        long started = System.nanoTime();
        Quote quote;
        try {
            quote = restClient.get()
                    .uri("/api/market-data/quotes/{symbol}", symbol)
                    .retrieve()
                    .body(Quote.class);
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().isSameCodeAs(HttpStatus.NOT_FOUND)) {
                log.debug("Price service has no quote for {}", symbol);
                return ReferencePrice.noQuote();
            }
            return unavailable(symbol, started, e);
        } catch (RestClientException | IllegalArgumentException e) {
            return unavailable(symbol, started, e);
        }
        log.debug("Price service quoted {} in {} ms", symbol, elapsedMs(started));
        if (quote == null || quote.getLast() == null || quote.getLast().signum() <= 0) {
            log.info("Price service has no positive last price for {}", symbol);
            return ReferencePrice.noQuote();
        }
        return ReferencePrice.quoted(quote.getLast());
    }

    private static ReferencePrice unavailable(String symbol, long started, RuntimeException e) {
        log.warn("Price service quote for {} failed after {} ms: {}: {}",
                symbol, elapsedMs(started), e.getClass().getSimpleName(), e.getMessage());
        return ReferencePrice.unavailable();
    }

    private static long elapsedMs(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
