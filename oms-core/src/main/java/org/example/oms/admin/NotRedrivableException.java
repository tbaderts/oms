package org.example.oms.admin;

/**
 * A dead letter that can never be redriven (SPEC-0099): it is not on the command consumer's
 * dead-letter topic, has no {@code kafka_dlt-original-topic} header naming the command topic, or has
 * no value. The command API answers 422 {@code urn:oms:error:not-redrivable}; nothing was written.
 */
public class NotRedrivableException extends RuntimeException {

    public NotRedrivableException(String message) {
        super(message);
    }
}
