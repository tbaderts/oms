package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

/** SPEC-0150 AC-7: the comparison itself, with columns that do drift. */
class CommandStringColumnsTest {

    @Test
    void aShortenedColumnIsReported() {
        Map<String, Integer> limits = Map.of("OrderRejectCmd.text", 255);

        assertThat(CommandStringColumns.drift(limits, Map.of("orders.reject_reason", 255))).isEmpty();
        assertThat(CommandStringColumns.drift(limits, Map.of("orders.reject_reason", 100)))
                .containsExactly("OrderRejectCmd.text allows 255 characters, orders.reject_reason holds 100");
        assertThat(CommandStringColumns.drift(limits, Map.of()))
                .containsExactly("OrderRejectCmd.text: no column orders.reject_reason");
    }

    @Test
    void aPropertyWithoutColumnsIsReported() {
        assertThat(CommandStringColumns.drift(Map.of("Order.newString", 255), Map.of()))
                .singleElement().asString().startsWith("Order.newString is not in COLUMNS");
    }

    /** The table and the commands name the same properties, so neither has a leftover. */
    @Test
    void theTableNamesEveryPropertyAndNoOther() {
        assertThat(CommandStringColumns.COLUMNS.keySet())
                .containsExactlyInAnyOrderElementsOf(CommandStringColumns.limits().keySet());
    }
}
