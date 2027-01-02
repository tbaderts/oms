package org.omslab.simulator.engine;

import java.math.BigDecimal;

/**
 * Where the engine's answers go. Each method is one FIX message the venue sends back, translated
 * into the OMS command it maps to; {@code CommandGateway} implements it over Kafka.
 *
 * <p>Every answer names its {@link Cause}, the OMS message it responds to, from which the command
 * header is built (SPEC-0025).
 *
 * <p>Every answer has a stable {@code commandId}, so a replayed event produces the same id and
 * oms-core refuses the answer as a duplicate. The id of a fill, bust or correction is derived from its
 * {@code execId}; every
 * other id is derived from the order's version in the OMS message being answered.
 */
public interface CommandSink {

    /** ExecutionReport ExecType=0 (New): the order is on the book. */
    void accept(Cause cause, String orderId, String commandId);

    /** ExecutionReport ExecType=F (Trade), with the order's instrument (SPEC-0069). */
    void fill(
            Cause cause,
            String orderId,
            Instrument instrument,
            String execId,
            BigDecimal lastQty,
            BigDecimal lastPx,
            BigDecimal cumQty,
            BigDecimal leavesQty,
            String commandId);

    /** ExecutionReport ExecType=H (Trade Cancel): the execution is taken off the order (SPEC-0202). */
    void bust(Cause cause, String orderId, String execId, String commandId);

    /** ExecutionReport ExecType=G (Trade Correct): execution {@code execId} replaces {@code execRefId} (SPEC-0202). */
    void correct(Cause cause, String orderId, String execRefId, String execId, BigDecimal lastQty, BigDecimal lastPx, String commandId);

    /** ExecutionReport ExecType=8 (Rejected). */
    void reject(Cause cause, String orderId, String reason, String commandId);

    /** ExecutionReport ExecType=4 (Canceled), solicited or unsolicited. */
    void cancel(Cause cause, String orderId, String reason, String commandId);

    /** ExecutionReport ExecType=5 (Replaced): the order now has the values it asked for (SPEC-0023). */
    void replace(Cause cause, String orderId, String commandId);

    /** OrderCancelReject (35=9). */
    void cancelReject(Cause cause, String orderId, String reason, String commandId);
}
