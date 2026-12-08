package org.example.oms.integration;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The shared world (SPEC-0113): one cached context for classes that need a database and command
 * topic apart from the default world, but no spies. Here: the dead-letter reader, whose
 * dead-letter topic must hold only the records it produced; the outbox inspector, whose summary is
 * compared with absolute gauges; and the snapshot upcast tests, whose projection rebuilds read every
 * order's events and which store rows of a newer schema version for a while.
 *
 * <p>A class here declares no context configuration of its own (no {@code @DynamicPropertySource},
 * {@code @TestPropertySource}, spy, mock or {@code @Import}), or it would start a context of its own.
 */
abstract class AbstractSharedWorldIntegrationTest extends AbstractFillFlowIntegrationTest {

    /** This world's command topic. */
    static final String COMMAND_TOPIC = "commands-shared";

    @DynamicPropertySource
    static void sharedWorld(DynamicPropertyRegistry registry) {
        isolate("shared", COMMAND_TOPIC);
        registry.add("spring.kafka.consumer.group-id", () -> "oms-shared");
    }
}
