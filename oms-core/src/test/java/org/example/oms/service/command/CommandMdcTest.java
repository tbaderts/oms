package org.example.oms.service.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** SPEC-0141 AC-8: a command's ids are in the MDC during its dispatch and gone after it. */
class CommandMdcTest {

    @BeforeEach
    @AfterEach
    void emptyMdc() {
        MDC.clear();
    }

    @Test
    void closingRestoresWhatWasThere() {
        MDC.put("traceId", "T-1");
        try (var outer = CommandMdc.open("OrderExpireCmd", "C-1", "R-1", "ORD-1")) {
            assertThat(MDC.getCopyOfContextMap()).isEqualTo(Map.of("traceId", "T-1",
                    "commandType", "OrderExpireCmd", "commandId", "C-1", "correlationId", "R-1", "orderId", "ORD-1"));

            try (var inner = CommandMdc.open("OrderCreateCmd", null, null, null)) {
                assertThat(MDC.getCopyOfContextMap()).as("a null id is absent, the outer command's does not show")
                        .isEqualTo(Map.of("traceId", "T-1", "commandType", "OrderCreateCmd"));
                CommandMdc.orderId("ORD-2");
                assertThat(MDC.get("orderId")).isEqualTo("ORD-2");
            }

            assertThat(MDC.get("commandType")).isEqualTo("OrderExpireCmd");
            assertThat(MDC.get("commandId")).isEqualTo("C-1");
            assertThat(MDC.get("correlationId")).isEqualTo("R-1");
            assertThat(MDC.get("orderId")).isEqualTo("ORD-1");
        }
        assertThat(MDC.getCopyOfContextMap()).isEqualTo(Map.of("traceId", "T-1"));
    }

    /** The console prints the ids in every line, and a client chooses them. */
    @Test
    void anIdWithALineBreakStaysOnOneLine() {
        try (var scope = CommandMdc.open("OrderCreateCmd", "C-1\nERROR forged", "R\r\n1", null)) {
            assertThat(MDC.get("commandId")).isEqualTo("C-1 ERROR forged");
            assertThat(MDC.get("correlationId")).isEqualTo("R 1");
        }
    }

    @Test
    void orderIdOutsideAScopeLeavesNothingBehind() {
        CommandMdc.orderId("ORD-1");

        assertThat(MDC.get("orderId")).isNull();
    }
}
