package org.example.simulator.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.example.simulator.config.SimulatorProperties.RandomFills;
import org.junit.jupiter.api.Test;

/** SPEC-0124 AC-1 to AC-4: the random fill model's quantities and prices. */
class RandomFillPlannerTest {

    private static final BigDecimal REFERENCE = new BigDecimal("170.00");
    private static final BigDecimal CENT = new BigDecimal("0.01");
    private static final BigDecimal ROUND_LOT = new BigDecimal("100");
    private static final Evaluation MARKET_BUY = Evaluation.accept(true, REFERENCE, false, null, true);

    private static FillPlanner planner(int maxFills, int priceTicks, long seed) {
        return FillPlanner.of(TestProperties.aapl170Random(
                new RandomFills(maxFills, 100, Duration.ofMillis(50), Duration.ofMillis(500), priceTicks, seed)));
    }

    // AC-1
    @Test
    void quantitiesAreRoundLotsAndSumToTheOrder() {
        FillPlanner planner = planner(6, 2, 7);
        assertTrue(planner instanceof RandomFillPlanner);
        for (String qty : List.of("1000", "250", "1234.5", "100", "199")) {
            BigDecimal quantity = new BigDecimal(qty);
            for (int run = 0; run < 200; run++) {
                List<PlannedFill> plan = planner.plan(quantity, MARKET_BUY);

                assertTrue(plan.size() >= 1 && plan.size() <= 6, qty + ": " + plan.size() + " fills");
                BigDecimal total = BigDecimal.ZERO;
                for (int i = 0; i < plan.size(); i++) {
                    BigDecimal fillQty = plan.get(i).qty();
                    assertTrue(fillQty.signum() > 0, qty + ": fill " + fillQty);
                    if (i < plan.size() - 1) {
                        assertEquals(0, fillQty.remainder(ROUND_LOT).signum(), qty + ": not a round lot " + fillQty);
                    }
                    total = total.add(fillQty);
                }
                assertEquals(0, quantity.compareTo(total), qty + ": fills sum to " + total);
                int lots = quantity.divideToIntegralValue(ROUND_LOT).intValue();
                assertTrue(plan.size() <= Math.max(1, lots), qty + ": more fills than round lots");
            }
        }
    }

    // AC-2
    @Test
    void mixOfSingleAndMultipleFills() {
        FillPlanner planner = planner(6, 2, 42);
        int single = 0;
        Set<Integer> counts = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            int n = planner.plan(new BigDecimal("1000"), MARKET_BUY).size();
            counts.add(n);
            if (n == 1) {
                single++;
            }
        }
        assertTrue(single >= 50, single + " single-fill orders of 500");
        assertTrue(500 - single >= 50, (500 - single) + " multi-fill orders of 500");
        assertTrue(counts.size() >= 3, "fill counts seen: " + counts);
    }

    // AC-3
    @Test
    void oddLotFillsOnce() {
        FillPlanner planner = planner(6, 2, 1);
        for (String qty : List.of("50", "0.5", "99.99999999")) {
            for (int run = 0; run < 50; run++) {
                List<PlannedFill> plan = planner.plan(new BigDecimal(qty), MARKET_BUY);
                assertEquals(1, plan.size(), qty);
                assertEquals(0, new BigDecimal(qty).compareTo(plan.get(0).qty()), qty);
            }
        }
    }

    // AC-4
    @Test
    void marketPricesStayWithinTicksOnTheGrid() {
        FillPlanner planner = planner(6, 2, 3);
        Set<BigDecimal> seen = new HashSet<>();
        for (int run = 0; run < 300; run++) {
            for (PlannedFill fill : planner.plan(new BigDecimal("1000"), MARKET_BUY)) {
                BigDecimal offset = fill.price().subtract(REFERENCE).abs();
                assertTrue(offset.compareTo(CENT.multiply(BigDecimal.TWO)) <= 0, "price " + fill.price());
                assertEquals(0, fill.price().remainder(CENT).signum(), "off the tick grid: " + fill.price());
                seen.add(fill.price().stripTrailingZeros());
            }
        }
        assertTrue(seen.size() > 1, "prices vary: " + seen);
    }

    // AC-4: the reference need not be on the grid; the base is rounded to the tick
    @Test
    void offGridReferenceIsRoundedToTheTick() {
        FillPlanner planner = planner(6, 0, 3);
        Evaluation offGrid = Evaluation.accept(true, new BigDecimal("170.1234"), false, null, true);
        for (PlannedFill fill : planner.plan(new BigDecimal("1000"), offGrid)) {
            assertEquals(0, new BigDecimal("170.12").compareTo(fill.price()), "price " + fill.price());
        }
        Evaluation penny = Evaluation.accept(true, new BigDecimal("0.123456"), false, null, false);
        for (PlannedFill fill : planner.plan(new BigDecimal("1000"), penny)) {
            assertEquals(0, new BigDecimal("0.1235").compareTo(fill.price()), "price " + fill.price());
        }
    }

    // AC-4 (review finding): around 1.00 the tick changes; a price at or above 1.00 is in whole cents
    @Test
    void pricesStayOnTheGridAcrossTheOneDollarTickBoundary() {
        FillPlanner planner = planner(6, 3, 19);
        for (String reference : List.of("0.9999", "0.9998", "1.00", "1.01")) {
            Evaluation evaluation = Evaluation.accept(true, new BigDecimal(reference), false, null, true);
            for (int run = 0; run < 200; run++) {
                for (PlannedFill fill : planner.plan(new BigDecimal("1000"), evaluation)) {
                    assertTrue(LimitPriceRules.tickViolation(fill.price()).isEmpty(),
                            reference + ": " + LimitPriceRules.tickViolation(fill.price()).orElse(""));
                }
            }
        }
    }

    // AC-4
    @Test
    void buyLimitIsNeverExceeded() {
        FillPlanner planner = planner(6, 5, 11);
        BigDecimal limit = new BigDecimal("170.01");
        Evaluation buyLimit = Evaluation.accept(true, REFERENCE, false, limit, true);
        for (int run = 0; run < 300; run++) {
            for (PlannedFill fill : planner.plan(new BigDecimal("1000"), buyLimit)) {
                assertTrue(fill.price().compareTo(limit) <= 0, "buy filled at " + fill.price() + " above " + limit);
            }
        }
    }

    // AC-4
    @Test
    void sellLimitIsNeverUndercut() {
        FillPlanner planner = planner(6, 5, 13);
        BigDecimal limit = new BigDecimal("169.99");
        Evaluation sellLimit = Evaluation.accept(true, REFERENCE, false, limit, false);
        for (int run = 0; run < 300; run++) {
            for (PlannedFill fill : planner.plan(new BigDecimal("1000"), sellLimit)) {
                assertTrue(fill.price().compareTo(limit) >= 0, "sell filled at " + fill.price() + " below " + limit);
            }
        }
    }

    @Test
    void priceIsNeverBelowOneTick() {
        FillPlanner planner = planner(6, 5, 17);
        Evaluation tiny = Evaluation.accept(true, new BigDecimal("0.0002"), false, null, false);
        for (int run = 0; run < 100; run++) {
            for (PlannedFill fill : planner.plan(new BigDecimal("1000"), tiny)) {
                assertTrue(fill.price().compareTo(new BigDecimal("0.0001")) >= 0, "price " + fill.price());
            }
        }
    }

    @Test
    void firstFillIsImmediateLaterOnesWithinTheDelays() {
        FillPlanner planner = planner(6, 2, 5);
        for (int run = 0; run < 100; run++) {
            List<PlannedFill> plan = planner.plan(new BigDecimal("1000"), MARKET_BUY);
            assertEquals(Duration.ZERO, plan.get(0).gap());
            for (PlannedFill later : plan.subList(1, plan.size())) {
                assertTrue(later.gap().toMillis() >= 50 && later.gap().toMillis() <= 500, "gap " + later.gap());
            }
        }
    }

    // AC-6 at the planner level: the same seed plans the same fills
    @Test
    void sameSeedSamePlans() {
        FillPlanner first = planner(6, 2, 99);
        FillPlanner second = planner(6, 2, 99);
        for (int run = 0; run < 50; run++) {
            assertEquals(first.plan(new BigDecimal("1000"), MARKET_BUY), second.plan(new BigDecimal("1000"), MARKET_BUY));
        }
    }
}
