package org.example.oms.load;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A client-credentials token for the load suite (SPEC-0097): oms-core's API needs a bearer token.
 * Fetched from the development identity provider and reused until 30 s before it expires. The suite
 * holds two: client {@code oms-dev-tools} (role {@code oms-client}) creates orders and reads, and
 * client {@code oms-ops-dev} (role {@code oms-ops}) sends {@code OrderCloseCmd} and scrapes
 * {@code /actuator/prometheus} (SPEC-0098). Settings: {@code OMS_LOAD_TOKEN_URI}, {@code OMS_LOAD_CLIENT_ID},
 * {@code OMS_LOAD_CLIENT_SECRET}, {@code OMS_LOAD_OPS_CLIENT_ID} and {@code OMS_LOAD_OPS_CLIENT_SECRET}, with
 * the compose stack's dev defaults; {@code OMS_LOAD_OPS_TOKEN} replaces the ops client with a token
 * obtained elsewhere.
 */
final class DevTokenClient {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration MARGIN = Duration.ofSeconds(30);

    private final HttpClient http;
    private final URI tokenUri;
    private final String clientId;
    private final String clientSecret;

    private String token;
    private Instant renewAt = Instant.MIN;
    private final boolean fixed;

    DevTokenClient(HttpClient http, String tokenUri, String clientId, String clientSecret) {
        this.http = http;
        this.tokenUri = URI.create(tokenUri);
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.fixed = false;
    }

    /** A client that always answers this token, as given (e.g. {@code OMS_LOAD_OPS_TOKEN}); never renewed. */
    private DevTokenClient(String token) {
        this.http = null;
        this.tokenUri = null;
        this.clientId = null;
        this.clientSecret = null;
        this.token = token;
        this.fixed = true;
    }

    /**
     * The ops token of the load suite (SPEC-0098): {@code fixedToken} when set (from
     * {@code OMS_LOAD_OPS_TOKEN}), else client credentials of this client.
     */
    static DevTokenClient ops(HttpClient http, String tokenUri, String clientId, String clientSecret, String fixedToken) {
        return fixedToken != null && !fixedToken.isBlank()
                ? new DevTokenClient(fixedToken.strip())
                : new DevTokenClient(http, tokenUri, clientId, clientSecret);
    }

    /** The {@code Authorization} header value, fetching a new token when the current one is near expiry. */
    synchronized String authorization() throws IOException, InterruptedException {
        if (!fixed && (token == null || Instant.now().isAfter(renewAt))) {
            fetch();
        }
        return "Bearer " + token;
    }

    private void fetch() throws IOException, InterruptedException {
        String basic = Base64.getEncoder().encodeToString(
                (encode(clientId) + ":" + encode(clientSecret)).getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(tokenUri)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header("Authorization", "Basic " + basic)
                        .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Token request to " + tokenUri + " as " + clientId + " answered "
                    + response.statusCode() + " (is the identity provider up: docker compose up -d keycloak?)");
        }
        JsonNode body = JSON.readTree(response.body());
        token = body.get("access_token").asString();
        long expiresIn = body.path("expires_in").asLong(60);
        renewAt = Instant.now().plusSeconds(expiresIn).minus(MARGIN);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
