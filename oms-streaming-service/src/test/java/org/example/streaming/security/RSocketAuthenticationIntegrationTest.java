package org.example.streaming.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.example.streaming.model.ExecutionDto;
import org.example.streaming.model.ExecutionEvent;
import org.example.streaming.model.OrderDto;
import org.example.streaming.model.OrderEvent;
import org.example.streaming.service.EventStreamProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.messaging.rsocket.RSocketRequester;
import org.springframework.messaging.rsocket.RSocketStrategies;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.rsocket.metadata.BearerTokenAuthenticationEncoder;
import org.springframework.security.rsocket.metadata.BearerTokenMetadata;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;

import io.rsocket.metadata.WellKnownMimeType;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/**
 * SPEC-0105 AC-8: over the real RSocket server (WebSocket, random port) with the service's own
 * security configuration, {@code orders.stream} and {@code executions.stream} end with an error and
 * deliver nothing without a token, with a token signed by an untrusted key, or with an expired one.
 * A valid token gets the stream, sent as oms-ui sends it ({@code message/x.rsocket.authentication.v0}
 * bearer metadata). The {@code health} route needs no token.
 */
@SpringBootTest
@TestPropertySource(properties = {
    "streaming.kafka.enabled=false",
    "spring.rsocket.server.port=0",
    "server.port=0"
})
class RSocketAuthenticationIntegrationTest {

    static final MimeType AUTHENTICATION = MimeTypeUtils.parseMimeType(WellKnownMimeType.MESSAGE_RSOCKET_AUTHENTICATION.getString());

    @TestConfiguration
    static class LocalIssuer {
        @Bean
        @Primary
        ReactiveJwtDecoder testJwtDecoder() {
            return TestTokens.decoder();
        }
    }

    @MockitoBean EventStreamProvider eventStreamProvider;

    @Autowired RSocketStrategies strategies;

    @Value("${local.rsocket.server.port}") int rsocketPort;

    private RSocketRequester requester;

    @BeforeEach
    void connect() {
        when(eventStreamProvider.getOrderEventStream(any(), any()))
                .thenReturn(Flux.just(OrderEvent.fromOrder(OrderDto.builder().orderId("O1").account("A1").build(), "UPDATE")));
        when(eventStreamProvider.getExecutionEventStream(any(), any()))
                .thenReturn(Flux.just(ExecutionEvent.fromExecution(ExecutionDto.builder().orderId("O1").execId("E1").build(), "F")));
        requester = RSocketRequester.builder()
                .rsocketStrategies(strategies.mutate().encoder(new BearerTokenAuthenticationEncoder()).build())
                .websocket(URI.create("ws://localhost:" + rsocketPort + "/trade-blotter/stream"));
    }

    @AfterEach
    void disconnect() {
        if (requester != null) {
            requester.dispose();
        }
    }

    @Test
    void streamsRejectMissingInvalidOrExpiredToken() {
        for (String route : List.of("orders.stream", "executions.stream")) {
            StepVerifier.create(requester.route(route).retrieveFlux(Object.class))
                    .expectError()
                    .verify(Duration.ofSeconds(10));
            for (String token : List.of(TestTokens.foreign("intruder"), TestTokens.expired("trader-1"))) {
                StepVerifier.create(withToken(route, token).retrieveFlux(Object.class))
                        .expectError()
                        .verify(Duration.ofSeconds(10));
            }
            StepVerifier.create(withToken(route, TestTokens.token("trader-1", List.of("A1"))).retrieveFlux(Object.class))
                    .expectNextCount(1)
                    .verifyComplete();
        }

        StepVerifier.create(requester.route("health").retrieveMono(String.class))
                .expectNext("OK")
                .verifyComplete();
    }

    private RSocketRequester.RetrieveSpec withToken(String route, String token) {
        return requester.route(route).metadata(new BearerTokenMetadata(token), AUTHENTICATION);
    }
}
