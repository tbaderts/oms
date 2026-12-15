package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0123 AC-4: {@code GET /api/query/instruments} answers which of the given symbols are active
 * instruments: the 027 seed and the 029 listing import, never an unknown or inactive one.
 */
class InstrumentQueryIntegrationTest extends AbstractFillFlowIntegrationTest {

    /** Inactive for this class only; not in the listing (ReferenceDataSeedTest). */
    private static final String INACTIVE = "ZZZQ";

    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void removeInactiveRow() {
        jdbc.update("delete from instrument where symbol = ?", INACTIVE);
    }

    @Test
    void listsActiveInstrumentsAmongTheGivenSymbols() throws Exception {
        jdbc.update("insert into instrument (symbol, name, active) values (?, 'inactive test instrument', false)", INACTIVE);

        mockMvc().perform(get("/api/query/instruments").param("symbols", "ZZZZ,F," + INACTIVE + ",AAPL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].symbol").value("AAPL"))
                .andExpect(jsonPath("$[0].name").value("Apple Inc"))
                .andExpect(jsonPath("$[1].symbol").value("F"))
                .andExpect(jsonPath("$[1].name").value("Ford Motor Company"));
    }

    @Test
    void rejectsTooManyOrOverlongSymbols() throws Exception {
        String tooMany = IntStream.rangeClosed(1, 101).mapToObj(i -> "S" + i).collect(Collectors.joining(","));
        String hundred = IntStream.rangeClosed(1, 100).mapToObj(i -> "S" + i).collect(Collectors.joining(","));

        assertEquals(400, statusOf("symbols", tooMany));
        assertEquals(400, statusOf("symbols", "X".repeat(65)));
        assertEquals(200, statusOf("symbols", hundred), "100 symbols are allowed");
        assertEquals(200, statusOf("symbols", "X".repeat(64)), "64 characters are allowed");
    }

    private int statusOf(String name, String value) throws Exception {
        return mockMvc().perform(get("/api/query/instruments").param(name, value)).andReturn().getResponse().getStatus();
    }
}
