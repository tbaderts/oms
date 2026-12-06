package org.example.streaming.client;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;

/**
 * A client-credentials access token for oms-core's query API (SPEC-0097), from the identity
 * provider's token endpoint ({@code streaming.oms.auth.*}), with HTTP Basic client authentication.
 *
 * <p>The token is cached until {@value #MARGIN_SECONDS} s before it expires, behind one shared
 * {@link Mono}, so concurrent subscriptions share one fetch. {@link #invalidate()} drops it (oms-core
 * answered 401). A failed fetch is not cached: the next call tries again. The secret is never logged.
 */
@Slf4j
@Component
public class ClientCredentialsTokenProvider {

    static final long MARGIN_SECONDS = 30;

    private record Token(String value, Duration ttl) {}

    private final WebClient webClient;
    private final String tokenUri;
    private final String clientId;
    private final String clientSecret;
    private volatile Mono<Token> cached;

    @Autowired
    public ClientCredentialsTokenProvider(
            @Value("${streaming.oms.auth.token-uri}") String tokenUri,
            @Value("${streaming.oms.auth.client-id}") String clientId,
            @Value("${streaming.oms.auth.client-secret}") String clientSecret) {
        this(WebClient.builder().build(), tokenUri, clientId, clientSecret);
    }

    ClientCredentialsTokenProvider(WebClient webClient, String tokenUri, String clientId, String clientSecret) {
        this.webClient = webClient;
        this.tokenUri = tokenUri;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.cached = newCache();
    }

    /** The current access token, fetched when there is none or it is about to expire. */
    public Mono<String> token() {
        return cached.map(Token::value);
    }

    /** Forgets the cached token, so the next {@link #token()} fetches a new one. */
    public void invalidate() {
        cached = newCache();
    }

    private Mono<Token> newCache() {
        return Mono.defer(this::fetch).cache(Token::ttl, error -> Duration.ZERO, () -> Duration.ZERO);
    }

    private Mono<Token> fetch() {
        return webClient.post()
                .uri(tokenUri)
                .headers(headers -> headers.setBasicAuth(clientId, clientSecret, java.nio.charset.StandardCharsets.UTF_8))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .body(BodyInserters.fromFormData("grant_type", "client_credentials"))
                .retrieve()
                .bodyToMono(JsonNode.class)
                .map(body -> {
                    String value = body.path("access_token").asString("");
                    if (value.isEmpty()) {
                        throw new IllegalStateException("The token response has no access_token");
                    }
                    long expiresIn = body.path("expires_in").asLong(60);
                    return new Token(value, Duration.ofSeconds(Math.max(0, expiresIn - MARGIN_SECONDS)));
                })
                .doOnError(error -> log.error("Could not obtain a client-credentials token from {} as {}: {}",
                        tokenUri, clientId, error.toString()));
    }
}
