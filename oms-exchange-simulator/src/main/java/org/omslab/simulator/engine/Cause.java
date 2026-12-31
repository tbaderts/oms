package org.omslab.simulator.engine;

import org.omslab.common.model.msg.OrderMessage;

/**
 * The OMS message an answer responds to: which order tree it belongs to and which event of the
 * order caused it (SPEC-0025). The answer's command header is built from it.
 *
 * @param rootOrderId the order tree, or null if the message had none
 * @param orderId the order answered
 * @param eventId the event the message answered publishes; the answer names it as its {@code causationId}
 */
public record Cause(String rootOrderId, String orderId, long eventId) {

    public static Cause of(OrderMessage message) {
        return new Cause(message.getRootOrderId(), message.getOrderId(), message.getEventId());
    }
}
