package org.omslab.simulator.kafka;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.omslab.common.model.msg.CommandHeader;
import org.omslab.simulator.engine.Cause;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Builds the header every command carries (SPEC-0025) from the OMS message being answered.
 *
 * <p>Every answer keeps the deterministic id the engine derives for it, so a replayed event yields a
 * duplicate oms-core refuses. A command without an id of its own gets a fresh UUID.
 */
@Component
public class CommandHeaders {

    static final String API_VERSION = "1.0.0";

    private final String producer;

    public CommandHeaders(@Value("${spring.application.name}") String producer) {
        this.producer = producer;
    }

    /** @param commandId the answer's own id, or null to generate one */
    public CommandHeader build(Cause cause, String commandId) {
        return CommandHeader.newBuilder()
                .setCommandId(commandId != null ? commandId : UUID.randomUUID().toString())
                .setCorrelationId(cause.rootOrderId() != null ? cause.rootOrderId() : cause.orderId())
                .setCausationId(Long.toString(cause.eventId()))
                .setSentAt(Instant.now().truncatedTo(ChronoUnit.MICROS))
                .setProducer(producer)
                .setApiVersion(API_VERSION)
                .build();
    }
}
