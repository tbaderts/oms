package org.example.oms.config;

import java.time.Instant;

import org.apache.avro.Schema;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.example.common.model.cmd.Command;
import org.example.common.model.msg.CommandHeader;
import org.example.oms.mapper.CommandHeaderMapper;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.example.oms.service.command.CommandOrigin;
import org.example.oms.service.command.CommandRegistry;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Consumes commands from Kafka.
 *
 * <p>Each value is a bare command record whose record name is its type and whose first field is
 * the shared {@code CommandHeader} (SPEC-0025). The value arrives as bytes and is decoded here, so
 * a record that cannot be handled reaches the dead-letter topic with its original bytes.
 *
 * <p>This listener deliberately does not catch exceptions. It used to catch {@code RuntimeException}
 * and return normally, which let the container commit the offset for a command that had failed — the
 * command was recorded as consumed and lost. Failing loudly hands the decision to the container's
 * error handler, which retries and then routes to the dead-letter topic.
 *
 * <p>Rejections that are not faults — a duplicate order, an invalid state transition — are reported
 * by the processors as unsuccessful results, not exceptions, and are logged and acknowledged here.
 * Retrying those would never succeed.
 *
 * <p>One kind of refusal is not acknowledged (SPEC-0135): a command that reports a fact of the venue
 * (its type's {@code RefusalPolicy} is {@code KEPT}) and is not a repeat of something applied. The
 * fact happened whether or not the OMS can apply it, so the listener throws
 * {@link VenueFactRefusedException} and the error handler writes the record to the dead-letter topic
 * at once, for an operator.
 *
 * @see KafkaConsumerConfig#commandErrorHandler
 */
@Component
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(
        prefix = "kafka",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = false)
public class CommandListener {

    private final CommandRegistry commandRegistry;
    private final CommandHeaderMapper commandHeaderMapper;
    private final CommandDecoder commandDecoder;
    private final CommandDispatcher commandDispatcher;
    private final MeterRegistry meterRegistry;

    static final String COMMANDS_CONSUMED = "oms.commands.consumed";
    static final String OUTCOME_APPLIED = "applied";
    static final String OUTCOME_REFUSED = "refused";
    static final String OUTCOME_FAILED = "failed";
    /** The type tag of a record that could not be decoded, so has no type. */
    static final String UNDECODABLE = "undecodable";
    static final String MDC_COMMAND_ID = "commandId";
    static final String MDC_CORRELATION_ID = "correlationId";

    @KafkaListener(
            topics = "${kafka.command-topic}",
            containerFactory = "kafkaListenerContainerFactory",
            groupId = "${spring.kafka.consumer.group-id}")
    public void consume(ConsumerRecord<String, byte[]> record) {
        // The SLA clock starts on delivery, which for a Kafka command is the boundary we control.
        // It therefore includes any consumer lag, which is the honest reading: an order sitting in a
        // partition is just as late as one sitting in our code.
        Instant receivedTime = Instant.now();
        SpecificRecord command;
        try {
            command = commandDecoder.decode(record.topic(), record.value());
        } catch (UndecodableCommandException e) {
            count(UNDECODABLE, OUTCOME_FAILED);
            throw e;
        }
        handle(command, receivedTime);
    }

    /**
     * Processes one decoded command record with its ids in the MDC, and counts the outcome:
     * applied, refused (an unsuccessful result, duplicates included; acknowledged, or for a kept
     * refusal thrown as {@link VenueFactRefusedException}) or failed (any other exception, retried
     * or dead-lettered; counted per attempt). The dispatcher logs each attempt in
     * the command log, with the header's producer as principal (SPEC-0046).
     */
    void handle(SpecificRecord command, Instant receivedTime) {
        String type = command.getClass().getSimpleName();
        CommandHeader header = headerOf(command);
        if (header != null) {
            MDC.put(MDC_COMMAND_ID, header.getCommandId());
            MDC.put(MDC_CORRELATION_ID, header.getCorrelationId());
        }
        try {
            log.info("New command: {}", command);
            Command cmd = toCommand(command);
            CommandDispatch outcome = commandDispatcher.dispatch(
                    cmd, CommandOrigin.kafka(header != null ? header.getProducer() : null, receivedTime));
            if (outcome instanceof CommandDispatch.Applied) {
                log.info("Processed {} from Kafka: orderId={}", type, outcome.orderId());
                count(type, OUTCOME_APPLIED);
            } else if (outcome instanceof CommandDispatch.Refused refused
                    && !refused.isRepeat()
                    && commandRegistry.keepsRefusal(cmd)) {
                // A fact of the venue the rules refuse: kept for an operator, not acknowledged
                // (SPEC-0135). The error handler writes the one WARN line, where it routes the record.
                count(type, OUTCOME_REFUSED);
                throw new VenueFactRefusedException(type, refused.orderId(), refused.commandId(), refused.reason());
            } else {
                // Refusals include redelivered duplicates; acknowledging them is what keeps the
                // command idempotent rather than endlessly retried.
                log.warn("{} refused: orderId={}, {}", type, outcome.orderId(), outcome.message());
                count(type, OUTCOME_REFUSED);
            }
        } catch (VenueFactRefusedException e) {
            // Counted refused above: a refusal, not a failed attempt.
            throw e;
        } catch (RuntimeException e) {
            count(type, OUTCOME_FAILED);
            throw e;
        } finally {
            MDC.remove(MDC_COMMAND_ID);
            MDC.remove(MDC_CORRELATION_ID);
        }
    }

    /**
     * The command a record carries, in the command API's model, with the header's ids copied in. A
     * record of a type without a registry entry throws: a contract problem, not a transient fault, so
     * it goes to the DLT with its original bytes rather than being dropped (SPEC-0106).
     */
    private Command toCommand(SpecificRecord command) {
        return commandHeaderMapper.apply(headerOf(command), commandRegistry.fromAvro(command));
    }

    /** Every command record starts with its header (SPEC-0025); null for any other record. */
    private static CommandHeader headerOf(SpecificRecord command) {
        Schema.Field field = command.getSchema().getField("header");
        return field != null && command.get(field.pos()) instanceof CommandHeader header ? header : null;
    }

    private void count(String type, String outcome) {
        meterRegistry.counter(COMMANDS_CONSUMED, "type", type, "outcome", outcome).increment();
    }
}
