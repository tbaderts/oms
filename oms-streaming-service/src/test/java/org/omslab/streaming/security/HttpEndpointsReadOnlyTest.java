package org.omslab.streaming.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.omslab.streaming.service.EventStreamProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.result.method.RequestMappingInfo;
import org.springframework.web.reactive.result.method.RequestMappingInfoHandlerMapping;

/**
 * SPEC-0195 AC-8: why the HTTP port needs no CSRF protection. Every endpoint only reads, the actuator
 * and the dev profile's test endpoints included.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("dev")
@TestPropertySource(properties = {
    "streaming.kafka.enabled=false",
    "spring.rsocket.server.port=0"
})
class HttpEndpointsReadOnlyTest {

    private static final Set<RequestMethod> READING = Set.of(RequestMethod.GET, RequestMethod.HEAD, RequestMethod.OPTIONS);

    @MockitoBean EventStreamProvider eventStreamProvider;

    @Autowired ApplicationContext context;

    @LocalServerPort int port;

    @Test
    void everyHttpEndpointOnlyReads() {
        Map<String, Set<RequestMethod>> endpoints = endpoints();

        assertTrue(endpoints.keySet().containsAll(List.of("/trade-blotter/metadata", "/api/test/health", "/actuator/health", "/actuator/metrics")),
                () -> "endpoints missing from the list: " + endpoints.keySet());
        endpoints.forEach((path, methods) -> {
            // No method at all means every method.
            assertFalse(methods.isEmpty(), path + " accepts every method");
            assertTrue(READING.containsAll(methods), path + " accepts " + methods);
        });
        // Endpoints of the functional kind would not be in the list above.
        assertEquals(Map.of(), context.getBeansOfType(RouterFunction.class));
    }

    @Test
    void aPostIsRefused() {
        WebTestClient client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();

        for (String path : endpoints().keySet()) {
            String url = path.replaceAll("\\{[^}]*}", "x").replace("/**", "/x");
            client.method(HttpMethod.POST).uri(url).exchange().expectStatus().is4xxClientError();
        }
    }

    /** Path pattern to accepted methods, over all handler mappings: controllers and the actuator. */
    private Map<String, Set<RequestMethod>> endpoints() {
        Map<String, Set<RequestMethod>> endpoints = new TreeMap<>();
        for (RequestMappingInfoHandlerMapping mapping : context.getBeansOfType(RequestMappingInfoHandlerMapping.class).values()) {
            for (RequestMappingInfo info : mapping.getHandlerMethods().keySet()) {
                info.getPatternsCondition().getPatterns().forEach(pattern -> endpoints
                        .computeIfAbsent(pattern.getPatternString(), p -> new TreeSet<>())
                        .addAll(info.getMethodsCondition().getMethods()));
            }
        }
        return endpoints;
    }
}
