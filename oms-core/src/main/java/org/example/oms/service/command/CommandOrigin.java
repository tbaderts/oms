package org.example.oms.service.command;

import java.time.Instant;

import org.example.oms.model.CommandLogEntry;
import org.example.oms.model.CommandSource;

/**
 * Where and when a command entered the OMS, and who sent it (SPEC-0046).
 *
 * @param source the entry point
 * @param principal who sent it: the authenticated caller on REST (SPEC-0097), the Kafka producer, or
 *     the scheduler job; cut to the width of the columns it is stored in, as it only says who sent the
 *     command (SPEC-0150)
 * @param receivedAt when it crossed the OMS boundary; also the SLA checkpoint
 * @param kafkaRecord the record that carried it (SPEC-0149); null for REST and the scheduler jobs
 */
public record CommandOrigin(CommandSource source, String principal, Instant receivedAt, KafkaRecord kafkaRecord) {

    /**
     * A command's Kafka record.
     *
     * @param position where it is in the command topic
     * @param key its key; null when it has none
     * @param redriveOf the held record it is the redrive of; null when it is not one
     */
    public record KafkaRecord(RecordPosition position, String key, RecordPosition redriveOf) {}

    public CommandOrigin {
        if (principal != null && principal.length() > CommandLogEntry.MAX_ID_LENGTH) {
            principal = principal.substring(0, CommandLogEntry.MAX_ID_LENGTH);
        }
    }

    public CommandOrigin(CommandSource source, String principal, Instant receivedAt) {
        this(source, principal, receivedAt, null);
    }

    /** REST: the authenticated caller (SPEC-0097), as named by the validated bearer token. */
    public static CommandOrigin rest(String principal, Instant receivedAt) {
        return new CommandOrigin(CommandSource.REST, principal, receivedAt);
    }

    public static CommandOrigin kafka(String producer, Instant receivedAt, KafkaRecord kafkaRecord) {
        return new CommandOrigin(CommandSource.KAFKA, producer, receivedAt, kafkaRecord);
    }

    public static CommandOrigin scheduler(String job, Instant receivedAt) {
        return new CommandOrigin(CommandSource.SCHEDULER, job, receivedAt);
    }
}
