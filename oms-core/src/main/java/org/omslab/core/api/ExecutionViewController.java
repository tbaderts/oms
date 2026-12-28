package org.omslab.core.api;

import java.time.OffsetDateTime;
import java.util.List;

import org.omslab.common.api.ExecutionsApi;
import org.omslab.common.model.query.ExecutionViewDto;
import org.omslab.common.model.query.PagedExecutionDto;
import org.omslab.core.mapper.ExecutionViewDtoMapper;
import org.omslab.core.mapper.QueryExecutionDtoMapper;
import org.omslab.core.service.ExecutionOrder;
import org.omslab.core.service.ExecutionQueryService;
import org.omslab.core.service.OrderExecutionProjectionQueryService;
import org.omslab.core.security.AccountEntitlementResolver;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;

/**
 * The two execution reads of the query API, which the generator puts in one interface:
 * <ul>
 *   <li>{@code /executions}: fills with the order as of each fill, from the order-execution
 *       projection, for booking and downstream systems (SPEC-0020);
 *   <li>{@code /executions/search}: stored fills, searched like orders (SPEC-0070).
 * </ul>
 */
@RestController
@RequestMapping("/api/query")
@RequiredArgsConstructor
public class ExecutionViewController implements ExecutionsApi {

    private static final int DEFAULT_LIMIT = 1000;

    private final OrderExecutionProjectionQueryService queryService;
    private final ExecutionViewDtoMapper mapper;
    private final ExecutionQueryService executionQueryService;
    private final QueryExecutionDtoMapper executionMapper;
    private final ObjectProvider<HttpServletRequest> requestProvider;
    private final AccountEntitlementResolver entitlements;

    @Override
    public ResponseEntity<List<ExecutionViewDto>> getExecutions(
            String orderId,
            String rootOrderId,
            String account,
            OffsetDateTime transactTimeFrom,
            OffsetDateTime transactTimeTo,
            Integer limit,
            String order) {
        return ResponseEntity.ok(mapper.toExecutionViewDtos(queryService.find(
                orderId,
                rootOrderId,
                account,
                transactTimeFrom != null ? transactTimeFrom.toInstant() : null,
                transactTimeTo != null ? transactTimeTo.toInstant() : null,
                limit != null ? limit : DEFAULT_LIMIT,
                ExecutionOrder.of(order),
                entitlements.current())));
    }

    /** Every query parameter except page, size and sort is a filter, as in the order search. */
    @Override
    public ResponseEntity<PagedExecutionDto> searchExecutions(Integer page, Integer size, String sort) {
        return ResponseEntity.ok(
                executionMapper.toPagedExecutionDto(executionQueryService.search(
                        SearchFilters.of(requestProvider.getIfAvailable()), page, size, sort, entitlements.current())));
    }
}
