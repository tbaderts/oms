package org.omslab.price.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0182 AC-1: a price service that never downloaded a listing answers 404, never its seed, or
 * oms-core would take the five seed symbols for the whole market.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class InstrumentListingSeedApiTest {

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oms.price.alpha-vantage.api-key", () -> "");
        registry.add("oms.price.data-dir", dataDir::toString);
        registry.add("oms.price.reference.scheduled", () -> "false");
    }

    @LocalServerPort
    int port;

    @Test
    void seedIsNotAListing() {
        record Answer(int status, String contentType, String body) {}
        Answer answer = RestClient.create().get()
                .uri("http://localhost:" + port + "/api/market-data/instruments/listing")
                .exchange((request, response) -> new Answer(response.getStatusCode().value(),
                        String.valueOf(response.getHeaders().getContentType()),
                        new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)));

        assertThat(answer.status()).isEqualTo(404);
        assertThat(answer.contentType()).startsWith("application/problem+json");
        assertThat(JsonPath.<String>read(answer.body(), "$.type")).isEqualTo("urn:oms:error:not-found");
        assertThat(answer.body()).doesNotContain("instruments\":").doesNotContain("MSFT");
    }
}
