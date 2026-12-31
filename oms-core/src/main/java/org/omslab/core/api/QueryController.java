package org.omslab.core.api;

import org.omslab.common.api.SearchApi;
import org.omslab.common.model.Order;
import org.omslab.common.model.query.PagedOrderDto;
import org.omslab.core.mapper.QueryOrderDtoMapper;
import org.omslab.core.security.AccountEntitlementResolver;
import org.omslab.core.service.OrderQueryService;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/query")
public class QueryController implements SearchApi {

    private final OrderQueryService service;
    private final QueryOrderDtoMapper mapper;
    private final ObjectProvider<HttpServletRequest> requestProvider;
    private final AccountEntitlementResolver entitlements;

    @Override
    public ResponseEntity<PagedOrderDto> searchOrders(
            @Nullable Integer page,
            @Nullable Integer size,
            @Nullable String sort) {
        Page<Order> orders = service.search(
                SearchFilters.of(requestProvider.getIfAvailable()), page, size, sort, entitlements.current());
        PagedOrderDto pagedDto = mapper.toPagedOrderDto(orders);
        return ResponseEntity.ok(pagedDto);
    }
}
