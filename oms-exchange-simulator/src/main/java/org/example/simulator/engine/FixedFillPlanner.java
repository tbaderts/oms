package org.example.simulator.engine;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The fixed fill model: {@code slices} equal slices ({@link FillSlicer}) at the evaluation's fill
 * price, {@code delay} apart, the first at once.
 */
final class FixedFillPlanner implements FillPlanner {

    private final int slices;
    private final Duration delay;

    FixedFillPlanner(int slices, Duration delay) {
        this.slices = slices;
        this.delay = delay;
    }

    @Override
    public List<PlannedFill> plan(BigDecimal quantity, Evaluation evaluation) {
        List<BigDecimal> quantities = FillSlicer.slice(quantity, slices);
        List<PlannedFill> plan = new ArrayList<>(quantities.size());
        for (int i = 0; i < quantities.size(); i++) {
            plan.add(new PlannedFill(quantities.get(i), evaluation.fillPrice(), i == 0 ? Duration.ZERO : delay));
        }
        return plan;
    }
}
