package org.omslab.core.service;

import org.apache.avro.specific.SpecificRecord;

/**
 * A message that carries its own payload, staged in the outbox in the command transaction.
 *
 * @param topic the target topic
 * @param messageKey the Kafka key (the order's partition key)
 * @param orderId the order the message is about; the relay publishes one order's rows in version
 *     order (SPEC-0047)
 * @param eventId the event that caused the message
 * @param orderVersion the order's version after that event
 * @param payload the Avro record to publish
 */
public record StagedMessage(
        String topic, String messageKey, String orderId, long eventId, long orderVersion, SpecificRecord payload) {}
