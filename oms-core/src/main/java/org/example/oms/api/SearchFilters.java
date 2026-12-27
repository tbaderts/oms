package org.example.oms.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The filters of an order or execution search: every request parameter except page, size and sort, with
 * all of its values. Each value is a condition of its own, and all apply (SPEC-0170).
 */
final class SearchFilters {

    private static final Set<String> CONTROL_PARAMS = Set.of("page", "size", "sort");

    private SearchFilters() {}

    static Map<String, List<String>> of(HttpServletRequest request) {
        Map<String, List<String>> filters = new LinkedHashMap<>();
        if (request != null) {
            request.getParameterMap().forEach((name, values) -> {
                if (!CONTROL_PARAMS.contains(name) && values != null) {
                    filters.put(name, List.of(values));
                }
            });
        }
        return filters;
    }
}
