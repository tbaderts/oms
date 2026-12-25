package org.example.oms.service.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

/** SPEC-0143: the scale and rounding of the running notional and the average price. */
class NotionalTest {

    @Test
    void ofIsTheExactProductAtScale16() {
        assertEquals(new BigDecimal("1000.0000000000000000"), Notional.of(new BigDecimal("100"), new BigDecimal("10.00")));
        // The smallest and the largest values two decimal(18,8) columns hold.
        assertEquals(new BigDecimal("0.0000000000000001"), Notional.of(new BigDecimal("0.00000001"), new BigDecimal("0.00000001")));
        assertEquals(new BigDecimal("99999999999999999800.0000000000000001"),
                Notional.of(new BigDecimal("9999999999.99999999"), new BigDecimal("9999999999.99999999")));
        assertThrows(ArithmeticException.class, () -> Notional.of(new BigDecimal("0.000000001"), new BigDecimal("0.00000001")),
                "never rounds");
    }

    @Test
    void avgPxIsNullWithoutQuantityAndRoundsHalfEvenAtScale8() {
        assertNull(Notional.avgPx(BigDecimal.ZERO, new BigDecimal("0.00000000")));
        assertEquals(new BigDecimal("1.66666667"), Notional.avgPx(new BigDecimal("5"), new BigDecimal("3")));
        assertEquals(new BigDecimal("1.00000000"), Notional.avgPx(new BigDecimal("2.00000001"), new BigDecimal("2")), "a tie, to the even digit");
    }
}
