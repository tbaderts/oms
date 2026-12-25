package org.example.oms.admin;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.example.common.model.cmd.CommandRedriveResult;
import org.example.kafka.errors.DeadLetters;
import org.example.oms.admin.RedriveAudit.Kind;
import org.example.oms.admin.RedriveAudit.Outcome;
import org.example.oms.kafka.CommandRedriveSender;
import org.example.oms.service.command.HeldKeys;
import org.example.oms.service.command.RecordPosition;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;

/**
 * Redrives one record of the command consumer's dead-letter topic back to the command topic
 * (SPEC-0099), with its original key, value and non-DLT headers plus {@value #REDRIVE_HEADER}.
 * oms-core then consumes it like any command; a repeated redrive is refused there as a duplicate
 * (FR-010). The call is in the command log (SPEC-0146).
 *
 * <p>A dead letter that holds its order's tree (SPEC-0149) is redriven only when no earlier one of the
 * tree is left, so the tree's commands are applied in their original order. It carries
 * {@value HeldKeys#REDRIVE_HOLD_HEADER}, which lets it pass the hold and releases it once handled.
 *
 * <p>The write is synchronous and direct, through {@link CommandRedriveSender}: the approved P-06
 * exception. It stages nothing in the database, and the answer carries where the record landed.
 * Every refusal happens before the write: a call answered 4xx or 503 has written nothing (except a
 * send whose acknowledgement was lost, which the 503 says may have happened and is safe to retry).
 */
@Slf4j
@Service
@Profile("!query")
public class CommandRedriveService {

    /** Header naming the dead letter a redriven command came from: {@code <dlt topic>/<partition>/<offset>}. */
    public static final String REDRIVE_HEADER = "oms-redrive-of";

    private static final String DLT_HEADER_PREFIX = "kafka_dlt-";

    private final DeadLetterReader reader;
    private final CommandRedriveSender sender;
    private final RedriveAudit audit;
    private final HeldKeys heldKeys;
    private final String commandTopic;
    private final String redrivableTopic;
    private final boolean kafkaEnabled;
    private final Duration sendTimeout;

    @Autowired
    public CommandRedriveService(
            DeadLetterReader reader,
            CommandRedriveSender sender,
            DeadLetters deadLetters,
            RedriveAudit audit,
            HeldKeys heldKeys,
            @Value("${kafka.command-topic}") String commandTopic,
            @Value("${kafka.enabled:false}") boolean kafkaEnabled) {
        this(reader, sender, deadLetters, audit, heldKeys, commandTopic, kafkaEnabled, DeadLetterReader.DEADLINE);
    }

    CommandRedriveService(
            DeadLetterReader reader, CommandRedriveSender sender, DeadLetters deadLetters, RedriveAudit audit,
            HeldKeys heldKeys, String commandTopic, boolean kafkaEnabled, Duration sendTimeout) {
        this.reader = reader;
        this.sender = sender;
        this.audit = audit;
        this.heldKeys = heldKeys;
        this.commandTopic = commandTopic;
        this.redrivableTopic = deadLetters.topicFor(commandTopic);
        this.kafkaEnabled = kafkaEnabled;
        this.sendTimeout = sendTimeout;
    }

    /**
     * Writes dead letter {@code topic/partition/offset} back to the command topic.
     *
     * @throws NotRedrivableException not the command dead-letter topic, or a record that does not name
     *     the command topic as its origin, or has no value, or an earlier dead letter of its order tree
     *     comes first
     * @throws AdminNotFoundException no record there
     * @throws DeadLetterUnavailableException Kafka disabled, unreachable, or the write not confirmed
     */
    public CommandRedriveResult redrive(String topic, int partition, long offset, String principal) {
        String target = topic + "/" + partition + "/" + offset;
        Outcome outcome = Outcome.ERROR;
        String detail = "";
        try {
            CommandRedriveResult result = doRedrive(topic, partition, offset, target);
            detail = "written to " + result.getTopic() + "/" + result.getPartition() + "/" + result.getOffset()
                    + " key=" + result.getKey();
            outcome = Outcome.REDRIVEN;
            return result;
        } catch (NotRedrivableException e) {
            outcome = Outcome.NOT_REDRIVABLE;
            detail = e.getMessage();
            throw e;
        } catch (AdminNotFoundException e) {
            outcome = Outcome.NOT_FOUND;
            detail = e.getMessage();
            throw e;
        } catch (DeadLetterUnavailableException e) {
            outcome = Outcome.UNAVAILABLE;
            detail = e.getMessage();
            throw e;
        } catch (RuntimeException e) {
            detail = e.toString();
            throw e;
        } finally {
            // No order id: the record is handled as bytes, and decoding it could fail the redrive.
            audit.record(Kind.COMMAND, target, outcome, principal, detail, null);
        }
    }

    private CommandRedriveResult doRedrive(String topic, int partition, long offset, String target) {
        if (!redrivableTopic.equals(topic)) {
            throw new NotRedrivableException("Only records of " + redrivableTopic + " can be redriven, not " + topic);
        }
        if (!kafkaEnabled) {
            throw new DeadLetterUnavailableException("Kafka is disabled in this oms-core (kafka.enabled=false)");
        }
        ConsumerRecord<byte[], byte[]> deadLetter = reader.rawRecord(topic, partition, offset);

        Header original = deadLetter.headers().lastHeader(DeadLetters.DltHeaders.DLT_ORIGINAL_TOPIC);
        if (original == null || original.value() == null) {
            throw new NotRedrivableException("Record " + target + " has no " + DeadLetters.DltHeaders.DLT_ORIGINAL_TOPIC
                    + " header");
        }
        String originalTopic = new String(original.value(), StandardCharsets.UTF_8);
        if (!commandTopic.equals(originalTopic)) {
            throw new NotRedrivableException("Original topic " + originalTopic + " of " + target
                    + " is not the command topic " + commandTopic);
        }
        if (deadLetter.value() == null) {
            throw new NotRedrivableException("Record " + target + " has no value");
        }

        RecordPosition hold = holdOf(deadLetter, originalTopic);
        if (hold != null) {
            refuseOutOfOrder(target, hold);
        }

        RecordHeaders headers = new RecordHeaders();
        for (Header header : deadLetter.headers()) {
            String key = header.key();
            if (key.startsWith(DLT_HEADER_PREFIX) || key.equals(DeadLetters.HEADER_SOURCE)
                    || key.equals(DeadLetters.HEADER_SERVICE) || key.equals(HeldKeys.HELD_BEHIND_HEADER)
                    // Of an earlier redrive that was dead-lettered again: that hold is gone.
                    || key.equals(HeldKeys.REDRIVE_HOLD_HEADER)) {
                continue;
            }
            headers.add(key, header.value());
        }
        headers.add(REDRIVE_HEADER, target.getBytes(StandardCharsets.UTF_8));
        if (hold != null) {
            headers.add(HeldKeys.REDRIVE_HOLD_HEADER, hold.toHeader());
        }
        String key = deadLetter.key() == null ? null : new String(deadLetter.key(), StandardCharsets.UTF_8);
        ProducerRecord<String, byte[]> record =
                new ProducerRecord<>(originalTopic, null, key, deadLetter.value(), headers);

        RecordMetadata written = send(record);
        if (hold != null) {
            markRedriven(hold);
        }
        return CommandRedriveResult.builder()
                .deadLetterTopic(topic)
                .deadLetterPartition(partition)
                .deadLetterOffset(offset)
                .topic(written.topic())
                .partition(written.partition())
                .offset(written.offset())
                .key(key)
                .build();
    }

    /** The hold this dead letter has, by the position its record had; null when it has none. */
    private RecordPosition holdOf(ConsumerRecord<byte[], byte[]> deadLetter, String originalTopic) {
        Header partition = deadLetter.headers().lastHeader(DeadLetters.DltHeaders.DLT_ORIGINAL_PARTITION);
        Header offset = deadLetter.headers().lastHeader(DeadLetters.DltHeaders.DLT_ORIGINAL_OFFSET);
        if (partition == null || partition.value() == null || partition.value().length != Integer.BYTES
                || offset == null || offset.value() == null || offset.value().length != Long.BYTES) {
            return null;
        }
        RecordPosition record = new RecordPosition(originalTopic, ByteBuffer.wrap(partition.value()).getInt(),
                ByteBuffer.wrap(offset.value()).getLong());
        return heldKeys.isHeld(record) ? record : null;
    }

    /**
     * An earlier dead letter of the tree goes first, and must have been handled: one that is only on its
     * way back may fail again, and this one would then run ahead of it.
     */
    private void refuseOutOfOrder(String target, RecordPosition hold) {
        heldKeys.earlierHold(hold).ifPresent(earlier -> {
            throw new NotRedrivableException(earlier.redriven()
                    ? "The dead letter of " + earlier.position() + " was redriven and is not handled yet; redrive " + target
                            + " when it is"
                    : "Redrive the dead letter of " + earlier.position() + " first, before " + target);
        });
    }

    /** The command is written: a note that fails must not answer the call with an error. */
    private void markRedriven(RecordPosition hold) {
        try {
            heldKeys.markRedriven(hold);
        } catch (DataAccessException e) {
            log.warn("The dead letter of {} was redriven, but its hold could not be marked: {}", hold, e.getMessage());
        }
    }

    private RecordMetadata send(ProducerRecord<String, byte[]> record) {
        String notConfirmed = "Could not confirm the write to " + record.topic()
                + "; it may have happened, and a retry is safe (a duplicate command is refused)";
        try {
            return sender.send(record).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new DeadLetterUnavailableException(notConfirmed + ": " + cause, cause);
        } catch (org.apache.kafka.common.KafkaException e) {
            throw new DeadLetterUnavailableException(notConfirmed + ": " + e, e);
        } catch (TimeoutException e) {
            throw new DeadLetterUnavailableException(
                    notConfirmed + ": no acknowledgement within " + sendTimeout.toSeconds() + " s", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DeadLetterUnavailableException(notConfirmed + ": interrupted", e);
        }
    }
}
