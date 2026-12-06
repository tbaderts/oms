package org.example.oms.kafka;

import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;

/**
 * Writes a redriven command back to its original topic (SPEC-0099). The one sanctioned direct Kafka
 * write outside {@code OutboxRelay} (an approved P-06 exception): a redrive writes nothing to the
 * database, so there is no database state for Kafka to disagree with, and the operator needs the
 * partition and offset in the answer. Implemented by the outbox's publisher with the existing
 * dead-letter producer, so no new producer is added. Only {@code CommandRedriveService} may use it
 * (ArchitectureRules, P-06).
 */
public interface CommandRedriveSender {

    /** Writes a redriven command record (raw bytes) to its original topic; completes with where it landed. */
    CompletableFuture<RecordMetadata> send(ProducerRecord<String, byte[]> record);
}
