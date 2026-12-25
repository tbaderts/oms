package org.example.oms.service.command;

/** What became of one dispatched command (SPEC-0046). An exception is the third outcome: failed. */
public sealed interface CommandDispatch {

    /** The order the command was about, when known. */
    String orderId();

    /** The text the command API answers with. */
    String message();

    /**
     * The command changed the order.
     *
     * @param resultId what the command API reports as the id: the order, or the execId of a fill
     * @param eventVersion the version of the event it appended
     * @param created whether it created a resource (an order or an execution): 201 on REST
     * @param facts what it did, as the {@code key=value} pairs of its log line (SPEC-0141)
     */
    record Applied(String orderId, String resultId, Long eventVersion, String message, boolean created, String facts)
            implements CommandDispatch {

        public Applied(String orderId, String resultId, Long eventVersion, String message, boolean created) {
            this(orderId, resultId, eventVersion, message, created, "");
        }
    }

    /**
     * The command was refused and changed nothing.
     *
     * @param reason why, as logged
     * @param duplicate refused because the order already applied its commandId
     * @param commandId the command's commandId, when it had one
     * @param notFound refused because the order it addresses does not exist: 404 on REST. Only the
     *     placement says so (SPEC-0022); other commands answer an unknown order with 400.
     * @param alreadyApplied refused because the fill it reports is already stored under its
     *     {@code (orderId, execId)} (SPEC-0135). REST answers it as a duplicate (409, SPEC-0145).
     */
    record Refused(
            String orderId, String reason, boolean duplicate, String commandId, String message, boolean notFound,
            boolean alreadyApplied)
            implements CommandDispatch {

        public Refused(String orderId, String reason, boolean duplicate, String commandId, String message) {
            this(orderId, reason, duplicate, commandId, message, false, false);
        }

        public Refused(String orderId, String reason, boolean duplicate, String commandId, String message, boolean notFound) {
            this(orderId, reason, duplicate, commandId, message, notFound, false);
        }

        /**
         * Whether the command repeats something the order already applied: its commandId, or the
         * fill it reports. A repeat is acknowledged on Kafka whatever its type (SPEC-0135).
         */
        public boolean isRepeat() {
            return duplicate || alreadyApplied;
        }
    }

    /** No processor handles this command type. */
    record Unsupported(String orderId, String type, String message) implements CommandDispatch {}
}
