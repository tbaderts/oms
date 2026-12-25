package org.example.oms.service.command;

import java.nio.charset.StandardCharsets;

import org.apache.kafka.common.header.Header;

/**
 * Where a record is in Kafka, written {@code <topic>/<partition>/<offset>} in headers, answers and
 * log lines (SPEC-0149).
 */
public record RecordPosition(String topic, int partition, long offset) {

    /** The position a header names; null without the header, or when its value is not a position. */
    public static RecordPosition of(Header header) {
        if (header == null || header.value() == null) {
            return null;
        }
        String[] parts = new String(header.value(), StandardCharsets.UTF_8).split("/", -1);
        if (parts.length != 3 || parts[0].isEmpty()) {
            return null;
        }
        try {
            return new RecordPosition(parts[0], Integer.parseInt(parts[1]), Long.parseLong(parts[2]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The position as a header's value. */
    public byte[] toHeader() {
        return toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return topic + "/" + partition + "/" + offset;
    }
}
