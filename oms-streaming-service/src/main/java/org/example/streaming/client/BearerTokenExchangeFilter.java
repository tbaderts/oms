package org.example.streaming.client;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;

import reactor.core.publisher.Mono;

/**
 * Sends {@code Authorization: Bearer <token>} on every oms-core request (SPEC-0097). When oms-core
 * answers 401 (the token expired early or keys rotated), the token is dropped and the request is sent
 * once more with a fresh one.
 */
public class BearerTokenExchangeFilter implements ExchangeFilterFunction {

    private final ClientCredentialsTokenProvider tokens;

    public BearerTokenExchangeFilter(ClientCredentialsTokenProvider tokens) {
        this.tokens = tokens;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        return send(request, next).flatMap(response -> {
            if (response.statusCode().value() != HttpStatus.UNAUTHORIZED.value()) {
                return Mono.just(response);
            }
            tokens.invalidate();
            return response.releaseBody().then(send(request, next));
        });
    }

    private Mono<ClientResponse> send(ClientRequest request, ExchangeFunction next) {
        return tokens.token().flatMap(token -> next.exchange(ClientRequest.from(request)
                .headers(headers -> headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .build()));
    }
}
