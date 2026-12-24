package org.example.oms.integration;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.example.oms.OmsApplication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.junit.jupiter.api.Tag;

/**
 * Base for integration tests that need Postgres and Kafka.
 *
 * <p>The containers are singletons, started once per JVM and stopped by Testcontainers' reaper,
 * rather than {@code @Container} fields. Spring caches the application context across test classes;
 * with per-class containers, the second subclass got a cached context still pointing at the
 * first class's stopped containers, and every database call failed.
 */
@SpringBootTest(classes = OmsApplication.class)
@Import(StubReferencePrices.class)
@Tag("integration")
public abstract class AbstractKafkaPostgresIntegrationTest {

    /**
     * The network the shared Postgres and the archive replica (SPEC-0052) share: the replica's
     * subscription reaches the primary as {@code oms-primary:5432}.
     */
    static final org.testcontainers.containers.Network NETWORK = org.testcontainers.containers.Network.newNetwork();

    static final String PRIMARY_ALIAS = "oms-primary";

    static final PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("oms")
                    .withUsername("oms")
                    .withPassword("oms")
                    .withNetwork(NETWORK)
                    .withNetworkAliases(PRIMARY_ALIAS)
                    .withStartupTimeout(TestWindows.CONTAINER_START)
                    // Every cached test context keeps its own connection pool open, and contexts in
                    // worlds of their own (isolate) add more; the default 100 is not enough for the
                    // whole suite. Logical WAL lets the archive replica subscribe (SPEC-0052).
                    .withCommand("postgres", "-c", "max_connections=300", "-c", "wal_level=logical",
                            // one slot and WAL sender per archive test world, plus temporary ones for
                            // each subscription's initial table sync
                            "-c", "max_replication_slots=32", "-c", "max_wal_senders=32");

    static final KafkaContainer kafka =
            new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.9.3"))
                    .withStartupTimeout(TestWindows.CONTAINER_START);

    /**
     * The outbound topics, created with several partitions before anything can auto-create them with
     * one. On a single partition every record trivially shares it, and a keying or ordering test
     * would prove nothing.
     */
    static final List<String> OUTBOUND_TOPICS = List.of("orders", "oms_executions", "oms_order_executions");

    static final int OUTBOUND_PARTITIONS = 3;

    /**
     * The price service of these tests (SPEC-0103), absent when a class turns the stub off. Quotes
     * {@link StubReferencePrices.Stub#DEFAULT_PRICE} unless a test says otherwise; reset after each test.
     */
    @Autowired(required = false)
    protected StubReferencePrices.Stub referencePrices;

    /**
     * The caller of REST commands sent through a MockMvc without the security filter chain, which most
     * integration tests use (SPEC-0097 D4): a caller holding all four OMS roles (SPEC-0098), so the
     * command API's role check lets every command type through. It is not a token authentication, so
     * the commands' principal is unchanged (none). Tests that go through the real filter chain call
     * {@link #noAmbientCaller()} first, so that only their requests' tokens count.
     */
    @BeforeEach
    void restCallerWithEveryRole() {
        TestSecurityContextHolder.setAuthentication(everyRole());
    }

    /**
     * An authenticated caller holding all four OMS roles and entitled to every account (SPEC-0105),
     * not a token authentication (no principal).
     */
    static TestingAuthenticationToken everyRole() {
        return org.example.oms.testsupport.EveryRoleCaller.authentication();
    }

    /**
     * A filter for a MockMvc without the security chain whose requests may come from worker threads,
     * which do not see the test thread's caller: a request on a thread without one runs as
     * {@link #everyRole()}.
     */
    static jakarta.servlet.Filter everyRoleOnAnyThread() {
        return (request, response, chain) -> {
            boolean absent = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication() == null;
            if (absent) {
                org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(everyRole());
            }
            try {
                chain.doFilter(request, response);
            } finally {
                if (absent) {
                    org.springframework.security.core.context.SecurityContextHolder.clearContext();
                }
            }
        };
    }

    @AfterEach
    void clearRestCaller() {
        TestSecurityContextHolder.clearContext();
    }

    /** No ambient caller on this thread: for tests whose requests go through the real filter chain. */
    protected static void noAmbientCaller() {
        TestSecurityContextHolder.clearContext();
    }

    @AfterEach
    void resetReferencePrices() {
        if (referencePrices != null) {
            referencePrices.reset();
        }
    }

    static {
        postgres.start();
        kafka.start();
        createOutboundTopics();
    }

    /**
     * A database of its own in the shared Postgres container, for test classes that must be the only
     * instances in their world (SPEC-0048). Advisory locks are per database, so leadership, the outbox
     * and the event log there belong to that class's contexts alone, whatever other cached test
     * contexts run against the default database. Created once, empty; Liquibase migrates it.
     */
    static synchronized String isolatedDatabaseUrl(String name) {
        String database = "oms_" + name;
        try (java.sql.Connection connection = java.sql.DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                java.sql.Statement statement = connection.createStatement()) {
            try (java.sql.ResultSet exists = statement.executeQuery(
                    "select 1 from pg_database where datname = '" + database + "'")) {
                if (!exists.next()) {
                    statement.execute("create database " + database);
                }
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("Could not create database " + database, e);
        }
        return postgres.getJdbcUrl().replace("/oms?", "/" + database + "?").replaceAll("/oms$", "/" + database);
    }

    private static void createOutboundTopics() {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            admin.createTopics(OUTBOUND_TOPICS.stream()
                            .map(name -> new NewTopic(name, OUTBOUND_PARTITIONS, (short) 1))
                            .toList())
                    .all()
                    .get(TestWindows.PATIENT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Could not create the outbound test topics", e);
        }
    }

    /**
     * The world an isolated class asked for, read once by {@link #registerCommonProperties}. Spring
     * runs a test class's {@code @DynamicPropertySource} methods subclass first, then this class's,
     * on one thread, and the last registration of a name wins, so a subclass cannot override this
     * class's values by registering them itself. It asks here instead, from its own
     * {@code @DynamicPropertySource} method, through {@link #isolate}.
     */
    private static final ThreadLocal<String[]> ISOLATED = new ThreadLocal<>();

    /** Run this class's context in database {@code oms_<name>} and on its own command topic (SPEC-0048). */
    protected static void isolate(String name, String commandTopic) {
        ISOLATED.set(new String[] {name, commandTopic});
    }

    @DynamicPropertySource
    static void registerCommonProperties(DynamicPropertyRegistry registry) {
        String[] isolated = ISOLATED.get();
        ISOLATED.remove();
        if (isolated == null) {
            registerProperties(registry, postgres::getJdbcUrl, "commands");
        } else {
            String url = isolatedDatabaseUrl(isolated[0]);
            registerProperties(registry, () -> url, isolated[1]);
        }
    }

    /** Every property the integration contexts share, with the database and command topic as given. */
    static void registerProperties(
            DynamicPropertyRegistry registry, java.util.function.Supplier<Object> datasourceUrl, String commandTopic) {
        registry.add("spring.datasource.url", datasourceUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);

        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);

        registry.add("spring.kafka.consumer.properties.schema.registry.url", () -> "mock://oms-it");
        registry.add("spring.kafka.producer.properties.schema.registry.url", () -> "mock://oms-it");
        // The mock registry starts empty; tests register as they go, as the compose dev setup does.
        registry.add("KAFKA_AUTO_REGISTER_SCHEMAS", () -> "true");
        registry.add("kafka.enabled", () -> "true");
        // Orders by state are cached per refresh (SPEC-0139): a test that changes orders sees them within 1 s.
        registry.add("oms.metrics.orders-by-state.refresh", () -> "1s");
        // Concurrency retries are unbounded (SPEC-0048); capped low here so a test outlasting the
        // retry budget stays fast.
        registry.add("kafka.consumer.concurrency-max-interval-ms", () -> "500");
        // The error policy's retry window (SPEC-0077), short so a test that outlasts it stays fast.
        registry.add("kafka.error-policy.retry-for", () -> "PT3S");
        registry.add("kafka.error-policy.initial-interval", () -> "PT0.1S");
        registry.add("kafka.error-policy.max-interval", () -> "PT0.5S");
        registry.add("kafka.command-topic", () -> commandTopic);
        registry.add("kafka.order-topic", () -> "orders");
        registry.add("kafka.execution-topic", () -> "oms_executions");
        registry.add("kafka.order-execution-topic", () -> "oms_order_executions");
        // The event-log reconciler (SPEC-0049) is run by the tests that need it, not on a schedule.
        registry.add("oms.reconciliation.enabled", () -> "false");
        // Bearer tokens are validated against a local issuer (SPEC-0097), never a real identity provider.
        org.example.oms.testsupport.TestJwtIssuer.shared().properties().forEach((name, value) -> registry.add(name, () -> value));
    }
}
