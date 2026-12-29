package org.omslab.core.config;

import java.time.Clock;
import java.time.Duration;

import org.omslab.core.service.instrument.InstrumentListingClient;
import org.omslab.core.service.limits.CircuitBreakingReferencePriceSource;
import org.omslab.core.service.limits.PriceServiceReferencePriceSource;
import org.omslab.core.service.limits.ReferencePriceSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;

/**
 * The price service client that values MARKET orders for the pre-trade limits (SPEC-0103). The
 * timeouts bound a refusal for an unavailable price service to about 4 s (connect 1 s, read 3 s),
 * inside the 5 s of SPEC-0103 AC-6. The calls are observed, so they appear in the command's trace.
 *
 * <p>The client sits behind a circuit breaker (SPEC-0138): after {@code failure-threshold}
 * consecutive "unavailable" answers, MARKET orders are refused at once for {@code open-for} rather
 * than each waiting out the timeouts. A threshold of 0 switches the breaker off.
 *
 * <p>The instrument sync has a client of its own (SPEC-0182), without the breaker: it asks once an
 * hour, for an answer of about 15,000 instruments, so it may wait longer to read it.
 */
@Configuration
public class PriceServiceConfig {

    @Bean
    public ReferencePriceSource referencePriceSource(
            ObservationRegistry observationRegistry,
            MeterRegistry meterRegistry,
            Clock clock,
            @Value("${oms.pre-trade.price-service.url:http://localhost:8098}") String url,
            @Value("${oms.pre-trade.price-service.connect-timeout:1s}") Duration connectTimeout,
            @Value("${oms.pre-trade.price-service.read-timeout:3s}") Duration readTimeout,
            @Value("${oms.pre-trade.price-service.circuit.failure-threshold:5}") int failureThreshold,
            @Value("${oms.pre-trade.price-service.circuit.open-for:30s}") Duration openFor) {
        PriceServiceReferencePriceSource client = new PriceServiceReferencePriceSource(
                restClient(observationRegistry, url, connectTimeout, readTimeout));
        return new CircuitBreakingReferencePriceSource(client, failureThreshold, openFor, clock, meterRegistry);
    }

    @Bean
    public InstrumentListingClient instrumentListingClient(
            ObservationRegistry observationRegistry,
            @Value("${oms.pre-trade.price-service.url:http://localhost:8098}") String url,
            @Value("${oms.pre-trade.price-service.connect-timeout:1s}") Duration connectTimeout,
            @Value("${oms.instrument-sync.read-timeout:20s}") Duration readTimeout) {
        return new InstrumentListingClient(restClient(observationRegistry, url, connectTimeout, readTimeout));
    }

    private static RestClient restClient(
            ObservationRegistry observationRegistry, String url, Duration connectTimeout, Duration readTimeout) {
        SimpleClientHttpRequestFactory timeouts = new SimpleClientHttpRequestFactory();
        timeouts.setConnectTimeout(connectTimeout);
        timeouts.setReadTimeout(readTimeout);
        return RestClient.builder()
                .requestFactory(timeouts)
                .observationRegistry(observationRegistry)
                .baseUrl(url)
                .build();
    }
}
