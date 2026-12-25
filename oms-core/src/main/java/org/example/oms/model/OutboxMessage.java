package org.example.oms.model;

import java.time.Instant;

import org.apache.commons.lang3.builder.ReflectionToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.hibernate.Hibernate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

/**
 * A message staged for publication to Kafka inside the same transaction as the state change that
 * produced it.
 *
 * <p>Rows are written by {@link org.example.oms.service.OrderEventAppender} and drained by
 * {@link org.example.oms.service.OutboxRelay}. The relay is what makes this an outbox rather than a
 * best-effort send: a row survives broker outages and process death, and is retried until it is
 * published or a human intervenes.
 */
@Entity
@Table(name = "outbox")
@SuperBuilder
@NoArgsConstructor
@Getter
public class OutboxMessage {

    /** Which message the row becomes; selects the payload column(s) to read. */
    public enum AggregateType {
        ORDER,
        EXECUTION,
        /**
         * A fill with the order it changed; reads both payload columns (SPEC-0019). Only rows staged
         * before SPEC-0020 have this type; the projection now stages the message as PROJECTION.
         */
        ORDER_EXECUTION,
        /** A message staged by a projection: {@link #payloadType} and {@link #payload} (SPEC-0020). */
        PROJECTION
    }

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "outbox_sequence")
    @SequenceGenerator(name = "outbox_sequence", sequenceName = "outbox_seq", allocationSize = 1)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "aggregate_type", nullable = false)
    private AggregateType aggregateType;

    /**
     * The Kafka partition key: the order's root order id, or its own order id when it has none. All
     * messages of one order tree therefore land on one partition of each topic.
     */
    @Column(name = "aggregate_id", nullable = false)
    private String aggregateId;

    /**
     * The order this row is about (SPEC-0047). A pointer row names it so the relay can read the
     * order's snapshot at publish time, and the relay publishes one order's rows in version order.
     * Null on rows staged before SPEC-0047, which carry their payloads.
     */
    @Column(name = "order_id")
    private String orderId;

    /** The execution an EXECUTION pointer row is about, with {@link #orderId} (SPEC-0047). */
    @Column(name = "exec_id")
    private String execId;

    /**
     * The correlation id of the command that staged the row, carried onto the relay's publish span
     * so a business flow can be found across the outbox (SPEC-0082); the root order id when the
     * command had none (SPEC-0145). Null on projection rows and on rows staged before SPEC-0082.
     */
    @Column(name = "correlation_id")
    private String correlationId;

    /**
     * The W3C {@code traceparent} of the command's span that staged the row (SPEC-0148): the relay publishes
     * the row in that trace, with its sampling decision. Null when the command ran in no trace and on rows
     * staged before SPEC-0148, which are published in a trace of their own.
     */
    @Column(name = "trace_parent", length = 64)
    private String traceParent;

    @Column(nullable = false)
    private String topic;

    /**
     * The event-log version this message corresponds to, published as the Avro {@code eventId}.
     *
     * <p>It equals the order's {@code txNr} at staging time (SPEC-0027: the order's version is the
     * version of its latest event). It is carried on the row so the publisher needs neither the
     * order row nor a join, and rows of the old {@code ORDER_EXECUTION} kind keep working.
     */
    @Column(name = "aggregate_version", nullable = false)
    private long aggregateVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", name = "order_payload")
    private Order orderPayload;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", name = "execution_payload")
    private Execution executionPayload;

    /** The Avro record's schema full name, for PROJECTION rows. */
    @Column(name = "payload_type")
    private String payloadType;

    /** The Avro record's binary encoding, for PROJECTION rows. */
    @Column(name = "payload")
    private byte[] payload;

    /**
     * The Schema Registry id of the schema {@link #payload} was encoded with (SPEC-0049). The relay
     * decodes with it as the writer schema and the current class as the reader, so a compatible
     * change to the record between staging and publishing does not fail the row. Null on rows
     * staged before SPEC-0049 or while the id was not yet known: those decode with the current
     * class schema.
     */
    @Column(name = "payload_schema_id")
    private Integer payloadSchemaId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Setter
    @Column(nullable = false)
    private int attempts;

    @Setter
    @Column(name = "last_error", length = 2000)
    private String lastError;

    /** When the current run of failures began: the start of the retry window (SPEC-0077). */
    @Column(name = "first_failed_at")
    private Instant firstFailedAt;

    /** The earliest the relay sends it again; null when it may be sent now. */
    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    /** When it stopped being sent (dead-lettered or refused by its dead-letter topic); null while pending. */
    @Column(name = "parked_at")
    private Instant parkedAt;

    /** The dead-letter topic it was written to; null when the topic refused it. */
    @Column(name = "dead_letter_topic")
    private String deadLetterTopic;

    /** Records a failed publication attempt so the relay can back off and operators can triage. */
    public void recordFailure(String error) {
        this.attempts++;
        this.lastError = truncate(error);
    }

    /**
     * A retryable failure (SPEC-0077): counts an attempt, starts the retry window on the first one,
     * and waits {@code backOff} before the next send.
     */
    public void recordRetryableFailure(String error, Instant now, java.time.Duration backOff) {
        recordFailure(error);
        if (firstFailedAt == null) {
            firstFailedAt = now;
        }
        nextAttemptAt = now.plus(backOff);
    }

    /** Stops sending it: dead-lettered to {@code topic}, or refused when {@code topic} is null. */
    public void park(String topic, String error, Instant now) {
        this.parkedAt = now;
        this.deadLetterTopic = topic;
        this.nextAttemptAt = null;
        if (error != null) {
            this.lastError = truncate(error);
        }
    }

    public boolean isParked() {
        return parkedAt != null;
    }

    /**
     * Records a transient failure (the broker or the schema registry unreachable): visible to
     * operators, but it costs no attempt, so an outage cannot exhaust the retry budget (SPEC-0026).
     * It also ends the current run of failures: once the broker is back, a new failure starts a fresh
     * retry window rather than one an outage used up (SPEC-0077).
     */
    public void recordTransientFailure(String error) {
        this.lastError = truncate(error);
        this.firstFailedAt = null;
        this.nextAttemptAt = null;
    }

    private static String truncate(String error) {
        return error == null ? null : error.substring(0, Math.min(error.length(), 2000));
    }

    @Override
    public final boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (other == null || Hibernate.getClass(this) != Hibernate.getClass(other)) {
            return false;
        }
        OutboxMessage that = (OutboxMessage) other;
        return id != null && id.equals(that.id);
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }

    @Override
    public String toString() {
        return ReflectionToStringBuilder.toString(this, ToStringStyle.JSON_STYLE);
    }
}
