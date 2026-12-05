package org.example.oms.integration;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.example.oms.service.limits.ReferencePrice;
import org.example.oms.service.limits.ReferencePriceSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * The price service of the integration tests (SPEC-0103): there is none under Testcontainers, so MARKET
 * orders are valued here. Quotes {@link Stub#DEFAULT_PRICE} for every symbol unless a test says
 * otherwise, and records the symbols it was asked for. Imported by
 * {@link AbstractKafkaPostgresIntegrationTest}, which resets it after each test; a class that wants the
 * real HTTP client sets {@code oms.test.stub-reference-prices=false}.
 */
@TestConfiguration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "oms.test.stub-reference-prices", havingValue = "true", matchIfMissing = true)
public class StubReferencePrices {

    @Bean
    @Primary
    Stub stubReferencePriceSource() {
        return new Stub();
    }

    /** The stub itself: per-symbol answers, a default, and the request log. */
    public static class Stub implements ReferencePriceSource {

        public static final BigDecimal DEFAULT_PRICE = new BigDecimal("100");

        private final Map<String, ReferencePrice> answers = new ConcurrentHashMap<>();
        private final List<String> requested = new CopyOnWriteArrayList<>();

        @Override
        public ReferencePrice lastPrice(String symbol) {
            requested.add(symbol);
            return answers.getOrDefault(symbol, ReferencePrice.quoted(DEFAULT_PRICE));
        }

        /** Quote this price for the symbol. */
        public void quote(String symbol, BigDecimal price) {
            answers.put(symbol, ReferencePrice.quoted(price));
        }

        /** Answer this for the symbol: {@link ReferencePrice#noQuote()} or {@link ReferencePrice#unavailable()}. */
        public void answer(String symbol, ReferencePrice answer) {
            answers.put(symbol, answer);
        }

        /** The symbols asked for since the last reset, in order. */
        public List<String> requested() {
            return List.copyOf(requested);
        }

        /** Back to the default price for every symbol, with an empty request log. */
        public void reset() {
            answers.clear();
            requested.clear();
        }
    }
}
