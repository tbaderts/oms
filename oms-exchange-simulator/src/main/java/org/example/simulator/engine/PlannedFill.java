package org.example.simulator.engine;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * One execution the venue intends to report for an order (SPEC-0124).
 *
 * @param qty the execution quantity, at the OMS quantity scale
 * @param price the execution price
 * @param gap how long after the previous execution of the order this one trades; zero for the first
 */
public record PlannedFill(BigDecimal qty, BigDecimal price, Duration gap) {}
