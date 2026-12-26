package org.example.simulator.engine;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.example.common.model.msg.CancelState;
import org.example.common.model.msg.OrderMessage;
import org.example.common.model.msg.State;
import org.example.simulator.config.SimulatorProperties;
import org.example.simulator.metrics.SimulatorMetrics;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import io.micrometer.context.ContextScheduledExecutorService;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

/**
 * The simulated venue's matching engine.
 *
 * <p>Everything runs on one thread, as in a real venue's matching engine: each order's events are
 * handled strictly in sequence, so a cancel request that arrives while an order is being filled
 * cancels exactly the quantity still open. The Kafka listener only enqueues.
 *
 * <p>The engine reacts to three things in the OMS's order stream and ignores everything else:
 *
 * <ul>
 *   <li>The first sight of an order in state UNACK: a NewOrderSingle. It is evaluated and
 *       rejected, or acknowledged and then filled, rested, or (IOC) cancelled.
 *   <li>A change of the order's cancel state into PCXL: an OrderCancelRequest. Open quantity is
 *       cancelled; otherwise the request is refused.
 *   <li>A change of the order's cancel state into PMOD: an OrderCancelReplaceRequest (SPEC-0023). An open
 *       order whose pending quantity is at least what is filled is replaced; otherwise it is refused.
 * </ul>
 *
 * <p>That is also what makes it idempotent: a redelivered order, or the OMS republishing the
 * order after applying the engine's own answers, triggers nothing. State is in memory only; after a
 * restart, cancel requests for earlier orders are refused as unknown.
 */
@Component
@Slf4j
public class ExchangeEngine {

    private final OrderEvaluator evaluator;
    private final SimulatorProperties properties;
    private final CommandSink sink;
    private final SimulatorMetrics metrics;
    /** How a marketable order is split into executions (SPEC-0124); engine-thread only. */
    private final FillPlanner planner;
    /**
     * Wrapped so that each task runs in the context it was submitted from: the answers to an order
     * continue the trace of the OrderMessage that caused them (SPEC-0033).
     */
    private final ScheduledExecutorService thread =
            ContextScheduledExecutorService.wrap(Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread t = new Thread(runnable, "exchange-engine");
                t.setDaemon(true);
                return t;
            }));

    /**
     * Engine-thread only. Insertion-ordered and capped at {@code maxTrackedOrders}: the oldest
     * order is forgotten first. Orders are not dropped as soon as they are terminal, because a Kafka
     * replay of their NewOrderSingle would then look new and be traded again.
     */
    private final Map<String, SimOrder> orders;

    /** States after which nothing more happens to an order in the OMS (SPEC-0029). */
    private static final Set<State> FINAL_STATES =
            EnumSet.of(State.FILLED, State.CXL, State.REJ, State.EXP, State.CLOSED);

    public ExchangeEngine(
            OrderEvaluator evaluator,
            SimulatorProperties properties,
            CommandSink sink,
            SimulatorMetrics metrics) {
        this.evaluator = evaluator;
        this.properties = properties;
        this.sink = sink;
        this.metrics = metrics;
        this.planner = FillPlanner.of(properties);
        int capacity = properties.maxTrackedOrders();
        this.orders =
                new LinkedHashMap<>() {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, SimOrder> eldest) {
                        return size() > capacity;
                    }
                };
    }

    /** Hands an order update from the OMS to the engine thread. Returns immediately. */
    public void onOrderMessage(OrderMessage message) {
        thread.execute(() -> withOrderContext(message.getOrderId(), () -> handle(message)));
    }

    /** Waits until everything enqueued so far has been handled. Fills scheduled with a delay may still be pending. */
    public void flush() {
        try {
            thread.submit(() -> {}).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while flushing the engine", e);
        } catch (ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Engine did not drain", e);
        }
    }

    @PreDestroy
    public void shutdown() {
        thread.shutdownNow();
    }

    // ----------------------------------------------------------------------------------------

    private void handle(OrderMessage message) {
        String orderId = message.getOrderId();
        // The venue works market orders only (SPEC-0022). A client order (leg CLI) stays in the OMS and
        // its market orders come here; a message without a leg comes from a producer that predates legs.
        if (!"MKT".equals(message.getLeg())) {
            log.debug("Order {} has leg {}; not a market order, not worked", orderId, message.getLeg());
            return;
        }
        SimOrder known = orders.get(orderId);
        CancelState cancelState = message.getCancelState();

        if (known == null) {
            SimOrder order = new SimOrder(orderId, message.getTransactTime());
            orders.put(orderId, order);
            if (message.getState() == State.UNACK && cancelState != CancelState.PCXL && cancelState != CancelState.PMOD) {
                newOrder(order, message);
            } else {
                // Not an order this venue was sent (or one it has forgotten since a restart).
                order.done = true;
                if (cancelState == CancelState.PCXL || cancelState == CancelState.PMOD) {
                    send(() -> sink.cancelReject(Cause.of(message), orderId, "Unknown order", commandId(orderId, "CXLREJ", message)), metrics::cancelReject, "cancel reject", orderId);
                }
            }
            order.lastCancelState = cancelState;
            return;
        }

        if (FINAL_STATES.contains(message.getState())) {
            // The OMS finished the order (expired, closed, cancelled, rejected, filled): stop working
            // it, so no scheduled fill follows (SPEC-0029).
            if (!known.done) {
                log.info("Order {} is {} in the OMS; no longer working it", orderId, message.getState());
            }
            known.done = true;
            known.lastCancelState = cancelState;
            return;
        }

        if (cancelState == CancelState.PCXL && known.lastCancelState != CancelState.PCXL) {
            cancelRequest(known, message);
        } else if (cancelState == CancelState.PMOD && known.lastCancelState != CancelState.PMOD) {
            replaceRequest(known, message);
        }
        known.lastCancelState = cancelState;
    }

    private void newOrder(SimOrder order, OrderMessage message) {
        metrics.orderReceived();
        order.cause = Cause.of(message);
        order.instrument = Instrument.of(message);
        Evaluation evaluation = evaluator.evaluate(message);

        if (!evaluation.accepted()) {
            order.done = true;
            log.info("Rejecting order {}: {}", order.orderId, evaluation.rejectReason());
            send(() -> sink.reject(order.cause, order.orderId, evaluation.rejectReason(), commandId(order.orderId, "REJ", message)), metrics::reject, "reject", order.orderId);
            return;
        }

        order.leavesQty = message.getOrderQty().setScale(FillSlicer.QUANTITY_SCALE);
        log.info(
                "Accepting order {}: marketable={}, ioc={}, fillPrice={}",
                order.orderId,
                evaluation.marketable(),
                evaluation.ioc(),
                evaluation.fillPrice());
        send(() -> sink.accept(order.cause, order.orderId, commandId(order.orderId, "ACK", message)), metrics::ack, "accept", order.orderId);

        if (evaluation.marketable()) {
            List<PlannedFill> plan = planner.plan(order.leavesQty, evaluation);
            log.info("Planned {} fills for order {}", plan.size(), order.orderId);
            executePlan(order, plan, 0);
        } else if (evaluation.ioc()) {
            order.done = true;
            send(() -> sink.cancel(order.cause, order.orderId, "IOC order not marketable", commandId(order.orderId, "CXL", message)), metrics::cancel, "cancel", order.orderId);
        }
        // Otherwise the order rests until a cancel request arrives.
    }

    /**
     * Trades the plan from execution {@code from} on. An execution with no gap trades at once; the next
     * one with a gap is scheduled that long after the previous execution, so a late task never
     * shortens a gap (SPEC-0124). Stops as soon as the order is done: cancelled, finished by the OMS
     * or filled.
     */
    private void executePlan(SimOrder order, List<PlannedFill> plan, int from) {
        for (int i = from; i < plan.size() && !order.done; i++) {
            PlannedFill next = plan.get(i);
            if (i > from && next.gap().isPositive()) {
                int resume = i;
                thread.schedule(
                        () -> withOrderContext(order.orderId, () -> executePlan(order, plan, resume)),
                        next.gap().toMillis(),
                        TimeUnit.MILLISECONDS);
                return;
            }
            fill(order, next.qty(), next.price());
        }
    }

    private void fill(SimOrder order, BigDecimal scheduledQty, BigDecimal price) {
        if (order.done) {
            log.debug("Skipping fill for order {}: no longer open", order.orderId);
            return;
        }
        // A replace may have lowered the open quantity since this slice was scheduled (SPEC-0023).
        BigDecimal qty = scheduledQty.min(order.leavesQty);
        if (qty.signum() <= 0) {
            order.done = true;
            return;
        }
        order.fills++;
        order.cumQty = order.cumQty.add(qty);
        order.leavesQty = order.leavesQty.subtract(qty);
        if (order.leavesQty.signum() == 0) {
            order.done = true;
        }

        String execId = ExecIds.of(order.orderId, order.transactTime, order.fills);
        BigDecimal cum = order.cumQty;
        BigDecimal leaves = order.leavesQty;
        log.info("Filling order {}: execId={}, lastQty={}, lastPx={}, leaves={}", order.orderId, execId, qty, price, leaves);
        send(() -> sink.fill(order.cause, order.orderId, order.instrument, execId, qty, price, cum, leaves, fillCommandId(execId)), metrics::execution, "fill", order.orderId);
    }

    private void cancelRequest(SimOrder order, OrderMessage request) {
        if (order.isOpen()) {
            order.done = true;
            log.info("Cancelling order {} on request: {} open", order.orderId, order.leavesQty);
            send(() -> sink.cancel(Cause.of(request), order.orderId, "Cancelled on request", commandId(order.orderId, "CXL", request)), metrics::cancel, "cancel", order.orderId);
        } else {
            log.info("Refusing cancel request for order {}: nothing open", order.orderId);
            send(() -> sink.cancelReject(Cause.of(request), order.orderId, "Too late to cancel", commandId(order.orderId, "CXLREJ", request)), metrics::cancelReject, "cancel reject", order.orderId);
        }
    }

    /**
     * An OrderCancelReplaceRequest: an open order is replaced when its pending quantity, if any, is at least
     * what it has filled; its open quantity follows the new quantity. A price change only affects later
     * evaluations, and fills already scheduled stay within the new open quantity.
     */
    private void replaceRequest(SimOrder order, OrderMessage request) {
        BigDecimal pendingQty = request.getPendingOrderQty();
        if (order.isOpen() && (pendingQty == null || pendingQty.compareTo(order.cumQty) >= 0)) {
            if (pendingQty != null) {
                order.leavesQty = pendingQty.setScale(FillSlicer.QUANTITY_SCALE).subtract(order.cumQty);
                order.done = order.leavesQty.signum() == 0;
            }
            log.info("Replacing order {} on request: orderQty {}, price {}, {} open",
                    order.orderId, pendingQty, request.getPendingPrice(), order.leavesQty);
            send(() -> sink.replace(Cause.of(request), order.orderId, commandId(order.orderId, "REPL", request)), metrics::replace, "replace", order.orderId);
        } else {
            log.info("Refusing replace request for order {}: {} filled, {} open", order.orderId, order.cumQty, order.leavesQty);
            send(() -> sink.cancelReject(Cause.of(request), order.orderId, "Too late to replace", commandId(order.orderId, "CXLREJ", request)), metrics::cancelReject, "cancel reject", order.orderId);
        }
    }

    /**
     * A failed send must not kill the engine thread, which would silently stop the venue for every
     * order. The order is left as it is in the OMS, as after a dropped venue connection.
     */
    private void send(Runnable action, Runnable count, String what, String orderId) {
        try {
            action.run();
            count.run();
        } catch (RuntimeException e) {
            log.error("Failed to send {} for order {}", what, orderId, e);
        }
    }

    /**
     * The id of an answer: the order, the kind of answer, and the event-log version of the OMS message
     * being answered. Stable across replays and simulator restarts, distinct for every new request.
     */
    private static String commandId(String orderId, String kind, OrderMessage trigger) {
        return trigger.getEventId() == null ? null : orderId + "-" + kind + "-" + trigger.getEventId();
    }

    /** The id of a fill: from its execId, which a replayed order repeats (SPEC-0087) and which no other fill has. */
    private static String fillCommandId(String execId) {
        return "FILL-" + execId;
    }

    private static void withOrderContext(String orderId, Runnable work) {
        MDC.put("orderId", orderId);
        try {
            work.run();
        } catch (RuntimeException e) {
            log.error("Engine failed while handling order {}", orderId, e);
        } finally {
            MDC.remove("orderId");
        }
    }
}
