package org.example.oms.integration;

import org.example.oms.OmsApplication;
import org.example.oms.repository.CommandLogRepository;
import org.example.oms.repository.OrderEventRepository;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * The Kafka-off world (SPEC-0113): one cached context, with Kafka off, for the classes that need
 * only a database. It runs in database {@code oms_kafka_off} of the shared Postgres container,
 * instead of a container per class. Each class wipes what it asserts on, or uses ids of its own.
 *
 * <p>The two repositories some classes here spy on are spied for all of them, so the context is the
 * same; a spy resets after each test and calls the real repository unless a test stubs it.
 *
 * <p>A class here declares no context configuration of its own (no {@code @DynamicPropertySource},
 * {@code @TestPropertySource}, spy, mock or {@code @Import}), or it would start a context of its own.
 */
@SpringBootTest(classes = OmsApplication.class)
@Tag("integration")
public abstract class AbstractKafkaOffIntegrationTest {

    /** This world's database in the shared container. */
    static final String WORLD = "kafka_off";

    @MockitoSpyBean protected CommandLogRepository commandLogRepository;
    @MockitoSpyBean protected OrderEventRepository orderEventRepository;

    @DynamicPropertySource
    static void kafkaOffWorld(DynamicPropertyRegistry registry) {
        String url = AbstractKafkaPostgresIntegrationTest.isolatedDatabaseUrl(WORLD);
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", AbstractKafkaPostgresIntegrationTest.postgres::getUsername);
        registry.add("spring.datasource.password", AbstractKafkaPostgresIntegrationTest.postgres::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("kafka.enabled", () -> "false");
        // As in the default world: the event-log reconciler (SPEC-0049) is run by the tests that need
        // it, not on a schedule. Scheduled, it would replay orders through the spied event log while a
        // class here asserts on that spy, whenever this cached context resumes with the run overdue.
        registry.add("oms.reconciliation.enabled", () -> "false");
        // No scheduled end of day either (ReplayHarness set this before it joined the world): it would
        // add events to a class's filled orders while the class counts them.
        registry.add("oms.end-of-day.enabled", () -> "false");
    }

    /** The shared Postgres container, for classes outside this package that create databases in it. */
    public static PostgreSQLContainer<?> container() {
        return AbstractKafkaPostgresIntegrationTest.postgres;
    }
}
