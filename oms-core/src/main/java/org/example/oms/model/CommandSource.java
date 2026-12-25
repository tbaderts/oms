package org.example.oms.model;

/** Where a command entered the OMS (SPEC-0046). Persisted by name in {@code command_log.source}. */
public enum CommandSource {
    /** The command API, {@code POST /api/command/execute}. */
    REST,
    /** The commands topic. */
    KAFKA,
    /** The OMS's own scheduled jobs: end-of-day close and expiry. */
    SCHEDULER,
    /** An operator's redrive of a dead letter or a parked outbox row; the row is the call, not a command (SPEC-0146). */
    REDRIVE
}
