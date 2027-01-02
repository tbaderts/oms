package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.omslab.common.model.State;
import org.omslab.common.model.msg.OrderAcceptCmd;
import org.omslab.common.model.msg.OrderRejectCmd;
import org.omslab.core.config.CommandDecoder;
import org.omslab.core.testsupport.StubSchemaRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0204 AC-7 and AC-8: a command whose schema cannot be read because the registry is away is retried within the
 * error policy's window (3 s here) and dead-lettered only after it.
 *
 * <p>A world of its own: its command decoder reads the schemas from a registry that the tests take away. Each test
 * sends a command type that the decoder has not decoded before, because a schema once read is cached.
 */
class RegistryOutageIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final String TOPIC = "commands-registry-outage";
    private static final String DLT = TOPIC + ".oms-core.DLT";
    private static final StubSchemaRegistry REGISTRY = new StubSchemaRegistry("oms-it");

    @DynamicPropertySource
    static void ownWorld(DynamicPropertyRegistry registry) {
        isolate("registry_outage", TOPIC);
        registry.add("spring.kafka.consumer.group-id", () -> "oms-registry-outage");
    }

    @TestConfiguration
    static class DecoderOnTheStub {
        @Bean
        @Primary
        CommandDecoder commandDecoderOnTheStub() {
            return new CommandDecoder(REGISTRY.consumerProperties());
        }
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired MeterRegistry meterRegistry;

    @AfterEach
    void registryIsBack() {
        REGISTRY.up();
    }

    /** AC-7. */
    @ParameterizedTest
    @ValueSource(strings = {"refused connection", "503"})
    void commandIsAppliedOnceWhenTheRegistryReturns(String outage) throws Exception {
        String orderId = createOrder(null, "ACC-PRJ", "CL-" + UUID.randomUUID());
        boolean refused = outage.equals("refused connection");
        double before = undecodedAttempts();
        if (refused) {
            REGISTRY.refuseConnections();
        } else {
            REGISTRY.unavailable();
        }

        send(orderId, refused
                ? new OrderAcceptCmd(TestCommands.header(), orderId)
                : new OrderRejectCmd(TestCommands.header(), orderId, "Unknown symbol"));
        awaitUntil(() -> undecodedAttempts() > before, "an attempt during the outage");
        REGISTRY.up();

        awaitUntil(() -> state(orderId) == (refused ? State.LIVE : State.REJ), "the command applied");
        Thread.sleep(TestWindows.QUIET.toMillis());
        assertThat(jdbc.queryForObject("select count(*) from order_events where order_id = ?", Integer.class, orderId))
                .as("the create and the command, once").isEqualTo(2);
        assertThat(deadLetters(orderId)).isEmpty();
        assertThat(holds(orderId)).isZero();
    }

    /** AC-8. */
    @Test
    void commandIsDeadLetteredAfterTheWindow() throws Exception {
        String orderId = createOrder(null, "ACC-PRJ", "CL-" + UUID.randomUUID());
        double before = undecodedAttempts();
        REGISTRY.refuseConnections();

        send(orderId, fill(orderId + "-E1", orderId, "10"));

        awaitUntil(() -> holds(orderId) == 1, "the order held behind its dead letter");
        awaitUntil(() -> !deadLetters(orderId).isEmpty(), "the dead letter");
        assertThat(undecodedAttempts() - before).as("attempts").isGreaterThan(1);
        List<byte[]> sent = values(TOPIC, orderId);
        assertThat(sent).hasSize(1);
        assertThat(deadLetters(orderId)).as("one dead letter with the original bytes").hasSize(1)
                .first().isEqualTo(sent.getFirst());
    }

    private double undecodedAttempts() {
        var counter = meterRegistry.find("oms.commands.consumed").tags("type", "undecodable", "outcome", "failed").counter();
        return counter == null ? 0 : counter.count();
    }

    private int holds(String orderId) {
        return jdbc.queryForObject("select count(*) from held_command_keys where record_key = ?", Integer.class, orderId);
    }

    private static List<byte[]> deadLetters(String key) {
        return values(DLT, key);
    }

    /** The values under {@code key} on the topic so far. */
    private static List<byte[]> values(String topic, String key) {
        List<byte[]> found = new ArrayList<>();
        try {
            TestConsumers.count(topic, record -> key.equals(record.key()) && found.add(record.value()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        return found;
    }
}
