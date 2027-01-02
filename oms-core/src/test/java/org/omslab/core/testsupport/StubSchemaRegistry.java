package org.omslab.core.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sun.net.httpserver.HttpServer;

import io.confluent.kafka.schemaregistry.testutil.MockSchemaRegistry;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import tools.jackson.databind.json.JsonMapper;

/**
 * A schema registry over HTTP that a test can take away (SPEC-0204). It serves the schemas of a mock
 * registry by id, answers 503, or refuses connections; its address stays the same.
 */
public final class StubSchemaRegistry implements AutoCloseable {

    private static final Pattern BY_ID = Pattern.compile("/schemas/ids/(\\d+)");

    private final String scope;
    private final int port;
    private HttpServer server;
    private volatile boolean unavailable;

    /** Serves the schemas registered at {@code mock://<scope>}. */
    public StubSchemaRegistry(String scope) {
        this.scope = scope;
        listen(0);
        this.port = server.getAddress().getPort();
    }

    /** The registry answers every request with the schema, or with 404 for an unknown id. */
    public synchronized void up() {
        unavailable = false;
        if (server == null) {
            listen(port);
        }
    }

    /** The registry answers every request with 503. */
    public synchronized void unavailable() {
        up();
        unavailable = true;
    }

    /** Nobody listens at the registry's address. */
    public synchronized void refuseConnections() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    /** Consumer settings that read schemas from here, without retries of the client's own. */
    public KafkaProperties consumerProperties() {
        KafkaProperties properties = new KafkaProperties();
        properties.getConsumer().getProperties().putAll(Map.of(
                "schema.registry.url", "http://127.0.0.1:" + port,
                "specific.avro.reader", "true",
                "max.retries", "0"));
        return properties;
    }

    private void listen(int onPort) {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", onPort), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            Matcher byId = BY_ID.matcher(exchange.getRequestURI().getPath());
            int status = unavailable ? 503 : 404;
            Object body = Map.of("error_code", unavailable ? 50301 : 40403, "message", unavailable ? "unavailable" : "Schema not found");
            if (!unavailable && byId.matches()) {
                try {
                    String schema = MockSchemaRegistry.getClientForScope(scope)
                            .getSchemaById(Integer.parseInt(byId.group(1))).canonicalString();
                    status = 200;
                    body = Map.of("schema", schema);
                } catch (Exception unknown) {
                    // stays a 404
                }
            }
            byte[] bytes = JsonMapper.shared().writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/vnd.schemaregistry.v1+json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @Override
    public void close() {
        refuseConnections();
    }
}
