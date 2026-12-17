package org.example.oms.service;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Tells which database constraint an integrity violation is about, so that only the constraint that
 * stands for a business rule (a duplicate, a lost race) is answered as one and any other violation
 * stays the fault it is (SPEC-0134).
 */
public final class ConstraintViolations {

    private ConstraintViolations() {}

    /** Whether {@code e} is a violation of the constraint with this name. */
    public static boolean names(DataIntegrityViolationException e, String constraint) {
        for (Throwable cause = e; cause != null && cause.getCause() != cause; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation && violation.getConstraintName() != null) {
                return constraint.equalsIgnoreCase(violation.getConstraintName());
            }
        }
        // No constraint name reported: fall back to the driver's message, which names it on Postgres.
        String detail = e.getMostSpecificCause().getMessage();
        return detail != null && detail.contains(constraint);
    }
}
