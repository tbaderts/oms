package org.example.oms.integration;

import org.example.oms.service.execution.tasks.PersistExecutionTask;
import org.example.oms.support.CommandPathLog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The world of the tests on what the command path logs (SPEC-0141): one cached context with a
 * database, command topic and consumer group of its own, a short lock timeout, and a task that can be
 * made to throw. The log is captured during each test.
 *
 * <p>Other cached contexts log in the same JVM, so a test picks the lines of its own orders
 * ({@link CommandPathLog.Line#isAbout}) before it counts.
 */
abstract class AbstractCommandLogLinesIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @DynamicPropertySource
    static void logLinesWorld(DynamicPropertyRegistry registry) {
        isolate("loglines", "commands-log-lines");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-log-lines");
        registry.add("DB_LOCK_TIMEOUT_MS", () -> "500");
    }

    @MockitoSpyBean PersistExecutionTask persistExecutionTask;
    @Autowired JdbcTemplate jdbc;

    final CommandPathLog log = new CommandPathLog();

    @BeforeEach
    void captureTheCommandPath() {
        log.start();
    }

    @AfterEach
    void releaseTheCommandPath() {
        log.stop();
    }

    /** Waits until the relay has published every message of the order. */
    void awaitPublished(String orderId) throws InterruptedException {
        awaitUntil(() -> jdbc.queryForObject("select count(*) from outbox where order_id = ?", Integer.class, orderId) == 0,
                orderId + " published");
    }
}
