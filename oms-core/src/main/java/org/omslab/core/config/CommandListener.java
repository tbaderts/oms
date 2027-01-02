package org.omslab.core.config;

import java.time.Instant;

import org.apache.avro.Schema;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.msg.CommandHeader;
import org.omslab.core.mapper.CommandHeaderMapper;
import org.omslab.core.service.command.CommandDispatch;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.command.CommandOrigin;
import org.omslab.core.service.command.CommandRegistry;
import org.omslab.core.service.command.HeldKeys;
import org.omslab.core.service.command.KeyHeldException;
import org.omslab.core.service.command.RecordPosition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;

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
 * by the processors as unsuccessful results, not exceptions, and are acknowledged here; the dispatcher logs them.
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
    private final HeldKeys heldKeys;
    private final MeterRegistry meterRegistry;

    static final String COMMANDS_CONSUMED = "oms.commands.consumed";
    static final String OUTCOME_APPLIED = "applied";
    static final String OUTCOME_REFUSED = "refused";
    static final String OUTCOME_FAILED = "failed";
    /** Not applied, because an earlier command of its order's tree is a dead letter (SPEC-0149). */
    static final String OUTCOME_HELD = "held";
    /** The type tag of a record that could not be decoded, so has no type: one count per attempt. */
    static final String UNDECODABLE = "undecodable";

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
        } catch (RuntimeException e) {
            // Bad bytes, or the schema registry is away (SPEC-0204): counted per attempt.
            count(UNDECODABLE, OUTCOME_FAILED);
            throw e;
        }
        RecordPosition redriveOf = RecordPosition.of(record.headers().lastHeader(HeldKeys.REDRIVE_HOLD_HEADER));
        CommandOrigin.KafkaRecord from = new CommandOrigin.KafkaRecord(
                new RecordPosition(record.topic(), record.partition(), record.offset()), record.key(), redriveOf);
        handle(command, receivedTime, from);
        // Applied, or refused for good: the commands behind it may go (SPEC-0149). When this fails the
        // record is delivered again, refused as a repeat, and released then.
        heldKeys.handled(from);
    }

    /**
     * Processes one decoded command record and counts the outcome:
     * applied, refused (an unsuccessful result, duplicates included; acknowledged, or for a kept
     * refusal thrown as {@link VenueFactRefusedException}), held (behind a dead-lettered command of the
     * order's tree, and dead-lettered too, SPEC-0149) or failed (any other exception, retried
     * or dead-lettered; counted per attempt). The dispatcher logs each attempt, in
     * the command log with the header's producer as principal (SPEC-0046) and in one line with the
     * command's ids (SPEC-0141); nothing is logged here.
     */
    void handle(SpecificRecord command, Instant receivedTime, CommandOrigin.KafkaRecord from) {
        String type = command.getClass().getSimpleName();
        CommandHeader header = headerOf(command);
        try {
            Command cmd = toCommand(command);
            CommandDispatch outcome = commandDispatcher.dispatch(
                    cmd, CommandOrigin.kafka(header != null ? header.getProducer() : null, receivedTime, from));
            if (outcome instanceof CommandDispatch.Applied) {
                count(type, OUTCOME_APPLIED);
            } else if (outcome instanceof CommandDispatch.Refused refused
                    && !refused.isRepeat()
                    && commandRegistry.keepsRefusal(cmd)) {
                // A fact of the venue the rules refuse: kept for an operator, not acknowledged
                // (SPEC-0135). The dispatcher logged the refusal; the error handler logs where the record went.
                count(type, OUTCOME_REFUSED);
                throw new VenueFactRefusedException(type, refused.orderId(), refused.commandId(), refused.reason());
            } else {
                // Refusals include redelivered duplicates; acknowledging them is what keeps the
                // command idempotent rather than endlessly retried.
                count(type, OUTCOME_REFUSED);
            }
        } catch (VenueFactRefusedException e) {
            // Counted refused above: a refusal, not a failed attempt.
            throw e;
        } catch (KeyHeldException e) {
            count(type, OUTCOME_HELD);
            throw e;
        } catch (RuntimeException e) {
            count(type, OUTCOME_FAILED);
            throw e;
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
