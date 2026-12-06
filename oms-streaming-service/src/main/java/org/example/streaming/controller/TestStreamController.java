package org.example.streaming.controller;

import java.time.Duration;

import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

/**
 * REST endpoints for checking the streaming service by hand (profile {@code dev}).
 *
 * <p>The unfiltered SSE order stream {@code /api/test/orders/stream} is gone (SPEC-0105): it showed
 * every account's orders to anyone. Orders and executions are streamed only over RSocket, to an
 * authenticated subscriber and limited to its accounts.
 */
@RestController
@RequestMapping("/api/test")
@Profile("dev")
@Slf4j
public class TestStreamController {

    /**
     * Health check for streaming service.
     * GET http://localhost:8092/api/test/health
     */
    @GetMapping("/health")
    public String health() {
        return "Streaming service is running!";
    }

    /**
     * Simple ping endpoint that streams a message every second.
     * GET http://localhost:8092/api/test/ping
     */
    @GetMapping(value = "/ping", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> ping() {
        return Flux.interval(Duration.ofSeconds(1))
                .map(i -> "ping " + i)
                .doOnSubscribe(sub -> log.info("Ping stream started"));
    }
}
