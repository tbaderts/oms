package org.omslab.simulator.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** A {@link CommandSink} that records what the engine would have sent, in order. */
public class RecordingSink implements CommandSink {

    public record Sent(
            String type,
            String orderId,
            String execId,
            BigDecimal lastQty,
            BigDecimal lastPx,
            String text,
            String commandId,
            Cause cause,
            Instrument instrument) {}

    private final List<Sent> sent = new ArrayList<>();
    /** Per fill, in order: when it was sent ({@link System#nanoTime()}) and the leaves it reported (SPEC-0124). */
    private final List<Long> fillNanos = new ArrayList<>();
    private final List<BigDecimal> fillLeaves = new ArrayList<>();

    @Override
    public synchronized void accept(Cause cause, String orderId, String commandId) {
        sent.add(new Sent("ACCEPT", orderId, null, null, null, null, commandId, cause, null));
    }

    @Override
    public synchronized void fill(
            Cause cause,
            String orderId,
            Instrument instrument,
            String execId,
            BigDecimal lastQty,
            BigDecimal lastPx,
            BigDecimal cumQty,
            BigDecimal leavesQty,
            String commandId) {
        sent.add(new Sent("FILL", orderId, execId, lastQty, lastPx, null, commandId, cause, instrument));
        fillNanos.add(System.nanoTime());
        fillLeaves.add(leavesQty);
    }

    @Override
    public synchronized void bust(Cause cause, String orderId, String execId, String commandId) {
        sent.add(new Sent("BUST", orderId, execId, null, null, null, commandId, cause, null));
    }

    /** {@code text} is the corrected execution's id. */
    @Override
    public synchronized void correct(Cause cause, String orderId, String execRefId, String execId, BigDecimal lastQty, BigDecimal lastPx, String commandId) {
        sent.add(new Sent("CORRECT", orderId, execId, lastQty, lastPx, execRefId, commandId, cause, null));
    }

    @Override
    public synchronized void reject(Cause cause, String orderId, String reason, String commandId) {
        sent.add(new Sent("REJECT", orderId, null, null, null, reason, commandId, cause, null));
    }

    @Override
    public synchronized void cancel(Cause cause, String orderId, String reason, String commandId) {
        sent.add(new Sent("CANCEL", orderId, null, null, null, reason, commandId, cause, null));
    }

    @Override
    public synchronized void cancelReject(Cause cause, String orderId, String reason, String commandId) {
        sent.add(new Sent("CANCEL_REJECT", orderId, null, null, null, reason, commandId, cause, null));
    }

    @Override
    public synchronized void replace(Cause cause, String orderId, String commandId) {
        sent.add(new Sent("REPLACE", orderId, null, null, null, null, commandId, cause, null));
    }

    public synchronized List<Sent> sent() {
        return List.copyOf(sent);
    }

    public synchronized List<String> types() {
        return sent.stream().map(Sent::type).toList();
    }

    public synchronized List<Long> fillNanos() {
        return List.copyOf(fillNanos);
    }

    public synchronized List<BigDecimal> fillLeaves() {
        return List.copyOf(fillLeaves);
    }
}
