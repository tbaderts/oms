package org.omslab.core.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** SPEC-0170 AC-3: which request parameters of a search are filters, and with which values. */
class SearchFiltersTest {

    @Test
    void everyValueOfARepeatedParameterApplies() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addParameter("symbol__like", "A", "B");
        request.addParameter("side", "BUY");

        assertEquals(Map.of("symbol__like", List.of("A", "B"), "side", List.of("BUY")), SearchFilters.of(request));
    }

    @Test
    void pageSizeAndSortAreNoFilters() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addParameter("page", "0");
        request.addParameter("size", "10");
        request.addParameter("sort", "id,DESC");

        assertEquals(Map.of(), SearchFilters.of(request));
        assertEquals(Map.of(), SearchFilters.of(null));
    }
}
