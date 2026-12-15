package org.example.simulator.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

/** SPEC-0124 AC-8: the fixed model plans exactly what fixed slicing did before. */
class FixedFillPlannerTest {

    private static final BigDecimal REFERENCE = new BigDecimal("170.00");

    @Test
    void threeSlicesAtReference() {
        FillPlanner planner = FillPlanner.of(TestProperties.aapl170(3, Duration.ofMillis(200), 100_000));

        List<PlannedFill> plan = planner.plan(new BigDecimal("100"), Evaluation.accept(true, REFERENCE, false, null, true));

        assertInstanceOf(FixedFillPlanner.class, planner);
        assertEquals(List.of(
                        new PlannedFill(new BigDecimal("33.00000000"), REFERENCE, Duration.ZERO),
                        new PlannedFill(new BigDecimal("33.00000000"), REFERENCE, Duration.ofMillis(200)),
                        new PlannedFill(new BigDecimal("34.00000000"), REFERENCE, Duration.ofMillis(200))),
                plan);
    }

    @Test
    void singleSliceWithoutDelay_isOneImmediateFill() {
        FillPlanner planner = FillPlanner.of(TestProperties.aapl170(1, Duration.ZERO, 100_000));

        List<PlannedFill> plan = planner.plan(new BigDecimal("250"), Evaluation.accept(true, REFERENCE, false, new BigDecimal("172.00"), true));

        assertEquals(List.of(new PlannedFill(new BigDecimal("250.00000000"), REFERENCE, Duration.ZERO)), plan);
    }
}
