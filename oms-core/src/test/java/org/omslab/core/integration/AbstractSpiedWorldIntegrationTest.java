package org.omslab.core.integration;

import org.omslab.core.service.MessagePublisher;
import org.omslab.core.service.OutboxDeadLetterPublisher;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.execution.tasks.StageOrderExecutionTask;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The spied world (SPEC-0113): one cached context for the classes that spy on the command dispatcher,
 * the outbox's publishers or the task that stages a fill's OrderExecution. Its own database, command
 * topic and consumer group, so a stubbed dispatcher is the only consumer of its command topic while a
 * class here runs. Spies reset after each test.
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
    @MockitoSpyBean StageOrderExecutionTask stageOrderExecution;
}
