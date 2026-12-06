package org.example.oms.integration;

import java.util.HashMap;
import java.util.Map;

import org.example.oms.OmsApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * A read-only query instance of oms-core for the SPEC-0021 tests: a full application context in the
 * {@code query} profile on the given database, as the {@code oms-query} container runs against the
 * replica. Kafka points at an address nothing listens on, so any attempt to use it would fail.
 *
 * <p>Its connections carry {@link #APPLICATION_NAME}, so a test can find its sessions (and any lock
 * they hold) in {@code pg_stat_activity}. Started like {@link SecondInstance}: settings as
 * command-line arguments, which outrank application.yml.
 */
final class QueryInstance {

    static final String APPLICATION_NAME = "oms-query-it";

    private QueryInstance() {}

    static ConfigurableApplicationContext start(String datasourceUrl, String username, String password,
            Map<String, Object> overrides) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("spring.profiles.active", "query");
        properties.put("spring.datasource.url", withApplicationName(datasourceUrl));
        properties.put("spring.datasource.username", username);
        properties.put("spring.datasource.password", password);
        properties.put("spring.jpa.hibernate.ddl-auto", "validate");
        properties.put("spring.kafka.bootstrap-servers", "localhost:1");
        properties.put("spring.kafka.consumer.properties.schema.registry.url", "mock://oms-query-it");
        properties.put("spring.kafka.producer.properties.schema.registry.url", "mock://oms-query-it");
        properties.put("server.port", "0");
        // Bearer tokens from the tests' local issuer (SPEC-0097).
        properties.putAll(org.example.oms.testsupport.TestJwtIssuer.shared().properties());
        properties.putAll(overrides);
        String[] arguments = properties.entrySet().stream()
                .map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
                .toArray(String[]::new);
        return new SpringApplicationBuilder(OmsApplication.class).run(arguments);
    }

    /** The JDBC URL with {@code ApplicationName}, which every connection the instance opens reports. */
    static String withApplicationName(String url) {
        return url + (url.contains("?") ? "&" : "?") + "ApplicationName=" + APPLICATION_NAME;
    }
}
