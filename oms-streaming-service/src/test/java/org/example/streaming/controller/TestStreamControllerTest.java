package org.example.streaming.controller;

import org.example.streaming.service.EventStreamProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * SPEC-0105 AC-10: the unfiltered dev SSE order stream is gone. The dev controller itself is still
 * loaded and answers, through the service's real HTTP security chain (open, as before), so the 404
 * is the endpoint's absence and nothing else.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("dev")
@TestPropertySource(properties = {
    "streaming.kafka.enabled=false",
    "spring.rsocket.server.port=0"
})
class TestStreamControllerTest {

    @MockitoBean EventStreamProvider eventStreamProvider;

    @LocalServerPort int port;
    @Autowired ApplicationContext context;

    @Test
    void ordersSseEndpointIsGone() {
        assertEquals(1, context.getBeanNamesForType(TestStreamController.class).length, "the dev controller is loaded");
        WebTestClient client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();

        client.get().uri("/api/test/orders/stream").exchange().expectStatus().isNotFound();
        client.get().uri("/api/test/health").exchange().expectStatus().isOk()
                .expectBody(String.class).isEqualTo("Streaming service is running!");
    }
}
