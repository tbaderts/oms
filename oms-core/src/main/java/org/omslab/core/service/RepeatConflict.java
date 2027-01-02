package org.omslab.core.service;

/**
 * An id that the order tree has already used, on a message with other content (SPEC-0205). Unlike a
 * repeat, the message was never applied: it is refused like any other command that breaks a rule.
 *
 * @param idName the field that was repeated, {@link #COMMAND_ID} or {@link #EXEC_ID}
 * @param id its value
 * @param reason what differs
 */
public record RepeatConflict(String idName, String id, String reason) {

    public static final String COMMAND_ID = "commandId";
    public static final String EXEC_ID = "execId";

    /** The order applied this id with other content. */
    public static RepeatConflict ofContent(String idName, String id, String orderId, String difference) {
        return new RepeatConflict(idName, id,
                idName + " " + id + " was already applied to order " + orderId + " with other content: " + difference);
    }

    /** Another order of the tree holds this commandId, from another command. */
    public static RepeatConflict onAnotherOrder(String commandId, String otherOrderId) {
        return new RepeatConflict(COMMAND_ID, commandId,
                COMMAND_ID + " " + commandId + " was already used by another command on order " + otherOrderId);
    }
}
