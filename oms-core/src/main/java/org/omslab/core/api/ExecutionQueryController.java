package org.omslab.core.api;

import org.omslab.common.api.ExecutionsApi;
import org.omslab.common.model.query.PagedExecutionDto;
import org.omslab.core.mapper.QueryExecutionDtoMapper;
import org.omslab.core.security.AccountEntitlementResolver;
import org.omslab.core.service.ExecutionQueryService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;

/** The stored fills in the query API, searched like orders (SPEC-0070). */
@RestController
@RequestMapping("/api/query")
@RequiredArgsConstructor
public class ExecutionQueryController implements ExecutionsApi {

    private final ExecutionQueryService queryService;
    private final QueryExecutionDtoMapper mapper;
    private final ObjectProvider<HttpServletRequest> requestProvider;
    private final AccountEntitlementResolver entitlements;

    /** Every query parameter except page, size and sort is a filter, as in the order search. */
    @Override
    public ResponseEntity<PagedExecutionDto> searchExecutions(Integer page, Integer size, String sort) {
        return ResponseEntity.ok(
                mapper.toPagedExecutionDto(queryService.search(
                        SearchFilters.of(requestProvider.getIfAvailable()), page, size, sort, entitlements.current())));
    }
}
