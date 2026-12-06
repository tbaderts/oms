package org.example.oms.service.command;

import java.time.Instant;

import org.example.oms.model.CommandSource;

/**
 * Where and when a command entered the OMS, and who sent it (SPEC-0046).
 *
 * @param source the entry point
 * @param principal who sent it: the authenticated caller on REST (SPEC-0097), the Kafka producer, or
 *     the scheduler job
 * @param receivedAt when it crossed the OMS boundary; also the SLA checkpoint
 */
public record CommandOrigin(CommandSource source, String principal, Instant receivedAt) {

    /** REST: the authenticated caller (SPEC-0097), as named by the validated bearer token. */
    public static CommandOrigin rest(String principal, Instant receivedAt) {
        return new CommandOrigin(CommandSource.REST, principal, receivedAt);
    }

    public static CommandOrigin kafka(String producer, Instant receivedAt) {
        return new CommandOrigin(CommandSource.KAFKA, producer, receivedAt);
    }

    public static CommandOrigin scheduler(String job, Instant receivedAt) {
        return new CommandOrigin(CommandSource.SCHEDULER, job, receivedAt);
    }
}
