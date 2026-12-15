package org.example.simulator.config;

/**
 * How the venue splits a marketable order into executions (SPEC-0124).
 *
 * <ul>
 *   <li>{@link #FIXED}: {@code fill-slices} equal slices at the reference price, {@code fill-delay}
 *       apart. Exact and predictable; the default, which tests and the load suite rely on.
 *   <li>{@link #RANDOM}: an exchange-like random number of round-lot executions at prices a few
 *       ticks around the reference, at random intervals ({@code random-fills}).
 * </ul>
 */
public enum FillModel {
    FIXED,
    RANDOM
}
