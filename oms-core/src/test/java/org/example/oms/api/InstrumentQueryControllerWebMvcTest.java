package org.example.oms.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.example.oms.mapper.InstrumentDtoMapper;
import org.example.oms.model.Instrument;
import org.example.oms.service.ReferenceDataService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** SPEC-0123 AC-4: the instruments query's parameters, answer and 400s. */
@ExtendWith(MockitoExtension.class)
class InstrumentQueryControllerWebMvcTest {

    @Mock ReferenceDataService referenceData;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        InstrumentQueryController controller =
                new InstrumentQueryController(referenceData, Mappers.getMapper(InstrumentDtoMapper.class));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void answersTheActiveInstrumentsAmongTheGivenSymbols() throws Exception {
        when(referenceData.activeInstruments(List.of("AAPL", "F", "ZZZZ")))
                .thenReturn(List.of(new Instrument("AAPL", "Apple Inc", true), new Instrument("F", "Ford Motor Company", true)));

        mockMvc.perform(get("/api/query/instruments").param("symbols", "AAPL,F,ZZZZ"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].symbol").value("AAPL"))
                .andExpect(jsonPath("$[0].name").value("Apple Inc"))
                .andExpect(jsonPath("$[1].symbol").value("F"))
                .andExpect(jsonPath("$[1].name").value("Ford Motor Company"));
    }

    /**
     * No {@code symbols} is a 400. The size limits are constraints of the {@code @Validated}
     * generated interface, enforced by Spring's method-validation proxy, which this standalone setup
     * does not have: {@code InstrumentQueryIntegrationTest} checks them.
     */
    @Test
    void rejectsMissingSymbols() throws Exception {
        mockMvc.perform(get("/api/query/instruments")).andExpect(status().isBadRequest());
        verify(referenceData, never()).activeInstruments(any());
    }
}
