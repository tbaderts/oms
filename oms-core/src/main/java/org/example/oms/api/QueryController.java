package org.example.oms.api;

import org.example.common.api.SearchApi;
import org.example.common.model.query.PagedOrderDto;
import org.example.oms.mapper.QueryOrderDtoMapper;
import org.example.oms.security.AccountEntitlementResolver;
import org.example.oms.service.OrderQueryService;
import org.example.oms.service.OrderSearchResult;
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
        OrderSearchResult result = service.search(
                SearchFilters.of(requestProvider.getIfAvailable()), page, size, sort, entitlements.current());
        PagedOrderDto pagedDto = mapper.toPagedOrderDto(result);
        return ResponseEntity.ok(pagedDto);
    }
}
