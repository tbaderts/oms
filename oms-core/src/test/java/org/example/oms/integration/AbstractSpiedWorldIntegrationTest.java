package org.example.oms.integration;

import org.example.oms.projection.OrderExecutionProjection;
import org.example.oms.service.MessagePublisher;
import org.example.oms.service.OutboxDeadLetterPublisher;
import org.example.oms.service.command.CommandDispatcher;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The spied world (SPEC-0113): one cached context for the classes that spy on the command dispatcher,
 * the outbox's publishers or the order-execution projection. Its own database, command topic and
 * consumer group, so a stubbed dispatcher is the only consumer of its command topic while a class here
 * runs. Spies reset after each test.
 *
 * <p>A class here declares no context configuration of its own (no {@code @DynamicPropertySource},
 * {@code @TestPropertySource}, spy, mock or {@code @Import}), or it would start a context of its own.
 */
abstract class AbstractSpiedWorldIntegrationTest extends AbstractFillFlowIntegrationTest {

    /** This world's command topic. */
    static final String COMMAND_TOPIC = "commands-spied";

    @DynamicPropertySource
    static void spiedWorld(DynamicPropertyRegistry registry) {
        isolate("spied", COMMAND_TOPIC);
        registry.add("spring.kafka.consumer.group-id", () -> "oms-spied");
    }

    @MockitoSpyBean CommandDispatcher commandDispatcher;
    @MockitoSpyBean MessagePublisher messagePublisher;
    @MockitoSpyBean OutboxDeadLetterPublisher deadLetterPublisher;
    @MockitoSpyBean OrderExecutionProjection projection;
}
