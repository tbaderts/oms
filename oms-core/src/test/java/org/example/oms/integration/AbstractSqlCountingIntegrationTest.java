package org.example.oms.integration;

import org.example.oms.OmsApplication;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The SQL-counting world (SPEC-0113): one cached context, with Kafka off, in database
 * {@code oms_sqlcount} of the shared container, for the classes that count statements. Every
 * statement passes through {@link SqlCounter}, Hibernate keeps statistics, and the pool is small.
 * Kafka is off, so the outbox rows a test writes stay in the table to be measured.
 *
 * <p>A class here declares no context configuration of its own (no {@code @DynamicPropertySource},
 * {@code @TestPropertySource}, spy, mock or {@code @Import}), or it would start a context of its own.
 */
@SpringBootTest(classes = OmsApplication.class)
@Tag("integration")
abstract class AbstractSqlCountingIntegrationTest {

    @DynamicPropertySource
    static void sqlCountingWorld(DynamicPropertyRegistry registry) {
        String url = AbstractKafkaPostgresIntegrationTest.isolatedDatabaseUrl("sqlcount");
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", AbstractKafkaPostgresIntegrationTest.postgres::getUsername);
        registry.add("spring.datasource.password", AbstractKafkaPostgresIntegrationTest.postgres::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.properties.hibernate.generate_statistics", () -> "true");
        registry.add("spring.jpa.properties.hibernate.session_factory.statement_inspector", SqlCounter.class::getName);
        registry.add("kafka.enabled", () -> "false");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "3");
        // As in the default world: the event-log reconciler (SPEC-0049) is not scheduled, so its
        // queries never land in a class's statement count.
        registry.add("oms.reconciliation.enabled", () -> "false");
    }
}
