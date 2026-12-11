package org.example.streaming.controller;

import org.example.streaming.service.EventStreamProvider;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * SPEC-0120 AC-4: the hand-made RSocket test page is gone. It streamed without a token, which the
 * service refuses since SPEC-0105, and loaded its scripts from a CDN.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
    "streaming.kafka.enabled=false",
    "spring.rsocket.server.port=0"
})
class StaticTestPageGoneTest {

    @MockitoBean EventStreamProvider eventStreamProvider;

    @LocalServerPort int port;

    @Test
    void testHtmlIsNotServed() {
        WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build()
                .get().uri("/test.html").exchange()
                .expectStatus().isNotFound();
    }
}
