package org.omslab.common.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.annotation.Annotation;

import org.junit.jupiter.api.Test;
import org.omslab.common.model.simulator.VenueInstruction;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** SPEC-0200 AC-6: the limits of an instruction to the simulated venue are in the generated model. */
class VenueInstructionContractTest {

    @Test
    void namesItsOrder() throws Exception {
        for (String getter : new String[] {"getSessionId", "getClOrdId"}) {
            assertNotNull(constraint(getter, NotNull.class));
            assertEquals(1, constraint(getter, Size.class).min());
            assertEquals(255, constraint(getter, Size.class).max());
        }
    }

    @Test
    void limitsQuantityAndDelay() throws Exception {
        assertEquals("0", constraint("getFillQty", DecimalMin.class).value());
        assertEquals("99999999999999", constraint("getFillQty", DecimalMax.class).value());
        assertEquals(0, constraint("getDelayMs", Min.class).value());
        assertEquals(60_000, constraint("getDelayMs", Max.class).value());
    }

    /** SPEC-0202 AC-10. */
    @Test
    void aCorrectedQuantityIsAboveZero() throws Exception {
        assertEquals("0", constraint("getCorrectedQty", DecimalMin.class).value());
        assertFalse(constraint("getCorrectedQty", DecimalMin.class).inclusive());
        assertEquals("9999999999", constraint("getCorrectedQty", DecimalMax.class).value());
    }

    @Test
    void rejectReasonIsOneLine() throws Exception {
        assertEquals(255, constraint("getRejectReason", Size.class).max());
        String pattern = constraint("getRejectReason", Pattern.class).regexp();
        assertTrue("no capacity für AAPL".matches(pattern), pattern);
        assertFalse("no\ncapacity".matches(pattern), pattern);
    }

    /** The generated builder ignores defaults, so the contract must promise none. */
    @Test
    void whatIsLeftOutIsNull() {
        VenueInstruction instruction = VenueInstruction.builder().sessionId("S").clOrdId("C").build();
        assertNull(instruction.getCancelRest());
        assertNull(instruction.getDelayMs());
        assertNull(instruction.getFault());
        assertNull(new VenueInstruction("S", "C").getCancelRest());
    }

    private static <A extends Annotation> A constraint(String getter, Class<A> type) throws NoSuchMethodException {
        A found = VenueInstruction.class.getMethod(getter).getAnnotation(type);
        assertNotNull(found, type.getSimpleName() + " on " + getter);
        return found;
    }
}
