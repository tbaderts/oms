package org.example.oms.api;

import java.util.Map;
import java.util.stream.Collectors;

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

        HttpServletRequest request = requestProvider.getIfAvailable();
        Map<String, String> allParams = request == null
                ? Map.of()
                : request.getParameterMap().entrySet().stream()
                        .filter(e -> e.getValue() != null && e.getValue().length > 0)
                        .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue()[0]));

        // Remove control params so they are not interpreted as filters
        Map<String, String> filterParams = allParams.entrySet().stream()
                .filter(
                        e -> !e.getKey().equals("page")
                                && !e.getKey().equals("size")
                                && !e.getKey().equals("sort"))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        OrderSearchResult result = service.search(filterParams, page, size, sort, entitlements.current());
        PagedOrderDto pagedDto = mapper.toPagedOrderDto(result);
        return ResponseEntity.ok(pagedDto);
    }
}
