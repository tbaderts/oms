package org.example.oms.config;

import java.time.Duration;

import org.example.oms.service.limits.PriceServiceReferencePriceSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import io.micrometer.observation.ObservationRegistry;

/**
 * The price service client that values MARKET orders for the pre-trade limits (SPEC-0103). The
 * timeouts bound a refusal for an unavailable price service to about 4 s (connect 1 s, read 3 s),
 * inside the 5 s of SPEC-0103 AC-6. The calls are observed, so they appear in the command's trace.
 */
@Configuration
public class PriceServiceConfig {

    @Bean
    public PriceServiceReferencePriceSource referencePriceSource(
            ObservationRegistry observationRegistry,
            @Value("${oms.pre-trade.price-service.url:http://localhost:8098}") String url,
            @Value("${oms.pre-trade.price-service.connect-timeout:1s}") Duration connectTimeout,
            @Value("${oms.pre-trade.price-service.read-timeout:3s}") Duration readTimeout) {
        SimpleClientHttpRequestFactory timeouts = new SimpleClientHttpRequestFactory();
        timeouts.setConnectTimeout(connectTimeout);
        timeouts.setReadTimeout(readTimeout);
        return new PriceServiceReferencePriceSource(RestClient.builder()
                .requestFactory(timeouts)
                .observationRegistry(observationRegistry)
                .baseUrl(url)
                .build());
    }
}
