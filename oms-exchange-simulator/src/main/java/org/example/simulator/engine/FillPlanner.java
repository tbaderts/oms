package org.example.simulator.engine;

import java.math.BigDecimal;
import java.util.List;

import org.example.simulator.config.SimulatorProperties;

/**
 * Decides, when a marketable order is accepted, the executions it trades in (SPEC-0124): how many,
 * how much each, at what price and how far apart. Called on the engine thread only.
 */
public interface FillPlanner {

    /**
     * The executions for a marketable quantity.
     *
     * @param quantity the quantity to fill, positive
     * @param evaluation the accepted, marketable evaluation of the order
     * @return at least one execution; the quantities sum to {@code quantity}
     */
    List<PlannedFill> plan(BigDecimal quantity, Evaluation evaluation);

    /** The planner for the configured fill model. */
    static FillPlanner of(SimulatorProperties properties) {
        return switch (properties.fillModel()) {
            case FIXED -> new FixedFillPlanner(properties.fillSlices(), properties.fillDelay());
            case RANDOM -> new RandomFillPlanner(properties.randomFills());
        };
    }
}
