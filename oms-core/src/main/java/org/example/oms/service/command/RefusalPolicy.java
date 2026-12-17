package org.example.oms.service.command;

/**
 * What becomes of a command of one type that the business rules refuse and that arrived over Kafka
 * (SPEC-0135). Each type states it in {@link CommandRegistrations}.
 *
 * <p>A repeat of something already applied (a known {@code commandId}, a stored {@code execId}) is
 * acknowledged whatever the type says: that is what makes redelivery idempotent.
 */
public enum RefusalPolicy {

    /**
     * The refusal is the answer: logged and acknowledged. For a request (a client's, a trader's,
     * operations' or a scheduler's), which its sender can make again.
     */
    FINAL,

    /**
     * The command reports a fact of the venue, which happened whether or not the OMS can apply it. A
     * refused one is written to the command dead-letter topic with its reason, for an operator to
     * redrive or to book.
     */
    KEPT
}
