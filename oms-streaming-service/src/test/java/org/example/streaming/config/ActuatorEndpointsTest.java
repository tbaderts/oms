package org.example.streaming.config;

import org.example.streaming.service.EventStreamProvider;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

/** SPEC-0168 AC-1: metrics are readable on /actuator/metrics, and there is no Prometheus endpoint. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
    "streaming.kafka.enabled=false",
    "spring.rsocket.server.port=0"
})
class ActuatorEndpointsTest {

    @MockitoBean EventStreamProvider eventStreamProvider;

    @LocalServerPort int port;

    @Test
    void prometheusEndpointIsGone() {
        WebTestClient client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();

        client.get().uri("/actuator/prometheus").exchange().expectStatus().isNotFound();
        client.get().uri("/actuator/metrics").exchange().expectStatus().isOk();
    }
}
