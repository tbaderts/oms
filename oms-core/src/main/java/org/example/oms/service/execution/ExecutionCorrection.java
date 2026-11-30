package org.example.oms.service.execution;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The correcting execution a correction brings (SPEC-0030): its own execId, the corrected quantity and
 * price, and the venue's time (null: the OMS's). Carried in the context under {@link #KEY}.
 */
public record ExecutionCorrection(String execId, BigDecimal lastQty, BigDecimal lastPx, Instant transactTime) {

    /** Context key. */
    public static final String KEY = "executionCorrection";
}
