package org.example.oms.service.tree;

/**
 * Marks a client order's cancel or price replace request to be fanned out to its open market orders
 * (SPEC-0023): set by the lifecycle validation, acted on by {@link FanOutToChildrenTask}.
 */
public final class FanOut {

    /** Context key, present (true) when the request fans out. */
    public static final String KEY = "fanOut";

    private FanOut() {}
}
