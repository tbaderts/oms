package org.example.simulator.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import java.util.random.RandomGenerator;

import org.example.simulator.config.SimulatorProperties.RandomFills;

/**
 * The random fill model (SPEC-0124): a marketable order trades the way it would against a real
 * book, in a varying number of round-lot prints at prices a few ticks around the reference, at
 * irregular intervals.
 *
 * <ul>
 *   <li><b>Count.</b> An order of {@code lots} round lots trades in a uniformly random number of
 *       executions between 1 and {@code min(maxFills, lots)}. An order smaller than one round lot
 *       trades at once, in one execution.
 *   <li><b>Sizes.</b> {@code count − 1} distinct cut points are drawn among the lot boundaries;
 *       every execution but the last is a whole number of lots, and the last takes what remains,
 *       odd lot and fraction included. The executions sum to the order quantity exactly.
 *   <li><b>Prices.</b> The reference, rounded to its tick ({@link LimitPriceRules#tickFor}), moved
 *       by a uniformly random number of ticks in {@code [−priceTicks, +priceTicks]}; never through
 *       the limit of a limit order and never below one tick.
 *   <li><b>Gaps.</b> The first execution trades at once; each later one a uniformly random
 *       {@code [minDelay, maxDelay]} after the previous.
 * </ul>
 *
 * <p>One generator draws everything, in a fixed order, on the engine thread only: with a seed, the
 * same sequence of orders gives the same executions.
 */
final class RandomFillPlanner implements FillPlanner {

    private final RandomFills settings;
    private final BigDecimal roundLot;
    private final RandomGenerator random;

    RandomFillPlanner(RandomFills settings) {
        this.settings = settings;
        this.roundLot = BigDecimal.valueOf(settings.roundLot());
        this.random = settings.seed() != null ? new Random(settings.seed()) : new Random();
    }

    @Override
    public List<PlannedFill> plan(BigDecimal quantity, Evaluation evaluation) {
        List<BigDecimal> quantities = quantities(quantity);
        List<PlannedFill> plan = new ArrayList<>(quantities.size());
        for (int i = 0; i < quantities.size(); i++) {
            Duration gap = i == 0 ? Duration.ZERO : gap();
            plan.add(new PlannedFill(quantities.get(i), price(evaluation), gap));
        }
        return plan;
    }

    private List<BigDecimal> quantities(BigDecimal quantity) {
        long lots = quantity.divideToIntegralValue(roundLot).longValueExact();
        BigDecimal whole = quantity.setScale(FillSlicer.QUANTITY_SCALE, RoundingMode.HALF_UP);
        if (lots <= 1) {
            return List.of(whole);
        }
        int count = 1 + random.nextInt((int) Math.min(settings.maxFills(), lots));

        // count − 1 distinct cut points among the interior lot boundaries 1 … lots − 1
        TreeSet<Long> cuts = new TreeSet<>();
        while (cuts.size() < count - 1) {
            cuts.add(random.nextLong(1, lots));
        }
        List<BigDecimal> result = new ArrayList<>(count);
        BigDecimal allocated = BigDecimal.ZERO;
        long previous = 0;
        for (long cut : cuts) {
            BigDecimal qty = roundLot.multiply(BigDecimal.valueOf(cut - previous));
            result.add(qty.setScale(FillSlicer.QUANTITY_SCALE));
            allocated = allocated.add(qty);
            previous = cut;
        }
        result.add(whole.subtract(allocated));
        return result;
    }

    private BigDecimal price(Evaluation evaluation) {
        BigDecimal reference = evaluation.fillPrice();
        BigDecimal tick = LimitPriceRules.tickFor(reference);
        BigDecimal base = reference.divide(tick, 0, RoundingMode.HALF_UP).multiply(tick);
        int offset = random.nextInt(-settings.priceTicks(), settings.priceTicks() + 1);
        BigDecimal price = base.add(tick.multiply(BigDecimal.valueOf(offset)));
        // Sub-penny ticks stop at 1.00: a price that crossed it is put on the cent grid.
        BigDecimal priceTick = LimitPriceRules.tickFor(price);
        if (priceTick.compareTo(tick) > 0) {
            price = price.divide(priceTick, 0, RoundingMode.HALF_UP).multiply(priceTick);
        }

        BigDecimal limit = evaluation.limitPrice();
        if (limit != null) {
            price = evaluation.buy() ? price.min(limit) : price.max(limit);
        }
        return price.max(tick);
    }

    private Duration gap() {
        long min = settings.minDelay().toMillis();
        long max = settings.maxDelay().toMillis();
        return Duration.ofMillis(min == max ? min : random.nextLong(min, max + 1));
    }
}
