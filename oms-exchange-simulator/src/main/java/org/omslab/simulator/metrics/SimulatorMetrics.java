package org.omslab.simulator.metrics;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Counts what the venue does, one counter per kind of answer, so a test run or a demo can be read
 * off Grafana: how many orders arrived, and how many were acked, filled, rejected or cancelled.
 * Each counter is incremented only after the answer has actually been sent.
 */
@Component
public class SimulatorMetrics {

    private final Counter ordersReceived;
    private final Counter acks;
    private final Counter executions;
    private final Counter rejects;
    private final Counter cancels;
    private final Counter cancelRejects;
    private final Counter replaces;
    private final Counter instructionsUsed;

    private final MeterRegistry registry;

    public SimulatorMetrics(MeterRegistry registry) {
        this.registry = registry;
        ordersReceived = counter(registry, "simulator.orders.received", "New orders received from the OMS");
        acks = counter(registry, "simulator.acks", "Orders acknowledged (ExecType=0)");
        executions = counter(registry, "simulator.executions", "Executions sent (ExecType=F)");
        rejects = counter(registry, "simulator.rejects", "Orders rejected (ExecType=8)");
        cancels = counter(registry, "simulator.cancels", "Orders cancelled (ExecType=4)");
        cancelRejects = counter(registry, "simulator.cancel.rejects", "Cancel requests refused (35=9)");
        replaces = counter(registry, "simulator.replaces", "Orders replaced (ExecType=5)");
        instructionsUsed = counter(registry, "simulator.instructions.used", "Orders answered as the control API instructed");
    }

    private static Counter counter(MeterRegistry registry, String name, String description) {
        return Counter.builder(name).description(description).register(registry);
    }

    public void orderReceived() {
        ordersReceived.increment();
    }

    public void ack() {
        acks.increment();
    }

    public void execution() {
        executions.increment();
    }

    public void reject() {
        rejects.increment();
    }

    public void cancel() {
        cancels.increment();
    }

    public void replace() {
        replaces.increment();
    }

    /** An order took its instruction (SPEC-0200). Counted when the order arrives, before any delay. */
    public void instructionUsed() {
        instructionsUsed.increment();
    }

    /** An order took an instruction with a fault (SPEC-0202). */
    public void fault(String fault) {
        Counter.builder("simulator.faults")
                .description("Orders whose answer the control API made go wrong, by fault")
                .tag("fault", fault)
                .register(registry)
                .increment();
    }

    public void cancelReject() {
        cancelRejects.increment();
    }

    /**
     * One reference price lookup (SPEC-0073, SPEC-0079): where its price came from (CACHE,
     * PRICE_SERVICE, STATIC, NONE) and why the price service's price was not used (FOUND when it was).
     */
    public void referencePriceLookup(String source, String outcome) {
        Counter.builder("simulator.reference.price.lookups")
                .description("Reference price lookups by where the price came from")
                .tag("source", source)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }
}
