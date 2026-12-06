package org.example.oms.api;

import java.util.List;

import org.example.common.api.OrdersApi;
import org.example.common.model.query.CommandLogEntryDto;
import org.example.common.model.query.OrderDto;
import org.example.common.model.query.OrderEventDto;
import org.example.oms.mapper.CommandLogEntryDtoMapper;
import org.example.oms.mapper.OrderEventDtoMapper;
import org.example.oms.mapper.QueryOrderDtoMapper;
import org.example.oms.service.CommandLogReadService;
import org.example.oms.service.OrderEventReadService;
import org.example.oms.service.OrderNotFoundException;
import org.example.oms.service.OrderQueryService;
import org.example.oms.security.AccountEntitlement;
import org.example.oms.security.AccountEntitlementResolver;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

/**
 * One order and its history as query API operations ({@code oms-query-api.yml}, tag Orders): the
 * order and its tree (SPEC-0021), its event log, what changed (SPEC-0035), and its command log, what
 * was asked and what became of it (SPEC-0046).
 *
 * <p>Every read answers only for orders of accounts the reader is entitled to (SPEC-0105); another
 * account's order answers 404, exactly like an unknown one.
 */
@RestController
@RequestMapping("/api/query")
@RequiredArgsConstructor
public class OrderQueryController implements OrdersApi {

    private final OrderQueryService orderQueryService;
    private final QueryOrderDtoMapper queryOrderDtoMapper;
    private final OrderEventReadService orderEventReadService;
    private final OrderEventDtoMapper orderEventDtoMapper;
    private final CommandLogReadService commandLogReadService;
    private final CommandLogEntryDtoMapper commandLogEntryDtoMapper;
    private final AccountEntitlementResolver entitlements;

    @Override
    public ResponseEntity<OrderDto> getOrder(String orderId) {
        return orderQueryService.findOrder(orderId, entitlements.current())
                .map(queryOrderDtoMapper::toOrderDtoWithEventVersion)
                .map(ResponseEntity::ok)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
    }

    @Override
    public ResponseEntity<List<OrderDto>> getOrderTree(String orderId) {
        return orderQueryService.findTree(orderId, entitlements.current())
                .map(queryOrderDtoMapper::toOrderDtosWithEventVersion)
                .map(ResponseEntity::ok)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
    }

    @Override
    public ResponseEntity<List<OrderEventDto>> getOrderEvents(String orderId, String execId) {
        requireVisible(orderId);
        return ResponseEntity.ok(
                orderEventDtoMapper.toOrderEventDtos(orderEventReadService.findByOrderId(orderId, execId)));
    }

    @Override
    public ResponseEntity<List<CommandLogEntryDto>> getOrderCommands(String orderId) {
        requireVisible(orderId);
        return ResponseEntity.ok(commandLogEntryDtoMapper.toDtos(commandLogReadService.findByOrderId(orderId)));
    }

    /**
     * The history reads answer for an order the reader may see (SPEC-0105, design D4). A reader
     * entitled to every account is not checked, so it keeps the empty array for an unknown order. Any
     * other reader gets 404 for an unknown order and for another account's order alike.
     */
    private void requireVisible(String orderId) {
        AccountEntitlement entitlement = entitlements.current();
        if (!entitlement.all() && orderQueryService.findOrder(orderId, entitlement).isEmpty()) {
            throw new OrderNotFoundException(orderId);
        }
    }
}
