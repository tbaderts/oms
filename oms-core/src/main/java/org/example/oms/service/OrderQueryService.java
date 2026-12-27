package org.example.oms.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.example.common.model.Order;
import org.example.oms.repository.OrderRepository;
import org.example.oms.security.AccountEntitlement;
import org.example.oms.security.AccountEntitlementSpecifications;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Service for querying orders using dynamic filters and pagination. Leverages Spring Data JPA
 * Specification pattern for flexible query construction.
 *
 * @see <a href="file:///oms-knowledge-base/framework/query-engine.md">Query Engine</a>
 * @see <a href="file:///oms-knowledge-base/domain/model/domain-model.md">Domain Model - Order Entity</a>
 */
@Service
@Transactional(readOnly = true)
@Slf4j
@RequiredArgsConstructor
public class OrderQueryService {

    private final OrderRepository repository;

    /**
     * Searches orders, each with its latest event-log version.
     *
     * <p>The version is the order row's own (SPEC-0027): the appender sets it with the event, in one
     * transaction, so it always belongs to the state on the page. A streaming subscriber therefore
     * never pairs a newer version with an older state and drops the live event that carries the
     * newer state.
     *
     * <p>Only orders of accounts the reader is entitled to match, in the query itself, so the page and
     * its total count hold entitled orders only; an {@code account} filter is intersected with the
     * entitlement (SPEC-0105).
     *
     * <p>The rows and the total are two statements. Repeatable read lets both see the same data, so a reader
     * who goes on while the total says so misses no row (SPEC-0173).
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OrderSearchResult search(Map<String, List<String>> params, Integer page, Integer size, String sort,
            AccountEntitlement entitlement) {
        log.info(
                "Searching orders with params: {}, page: {}, size: {}, sort: {}",
                params,
                page,
                size,
                sort);
        Pageable pageable = buildPageable(page, size, sort);
        Specification<Order> spec = OrderSpecifications.dynamic(params)
                .and(AccountEntitlementSpecifications.orders(entitlement));
        Page<Order> orders = repository.findAll(spec, pageable);
        // An order without events (version 0) has no eventVersion, as before.
        Map<String, Long> eventVersions =
                orders.getContent().stream()
                        .filter(order -> order.getTxNr() > 0)
                        .collect(Collectors.toMap(Order::getOrderId, Order::getTxNr));
        return new OrderSearchResult(orders, eventVersions);
    }

    /**
     * The order with this business orderId (SPEC-0021 {@code getOrder}); empty when there is none, or
     * when the reader is not entitled to its account, so that the two cannot be told apart (SPEC-0105).
     */
    @Transactional(readOnly = true)
    public Optional<Order> findOrder(String orderId, AccountEntitlement entitlement) {
        return repository.findByOrderId(orderId).filter(order -> entitlement.permits(order.getAccount()));
    }

    /**
     * The tree rooted at this orderId (SPEC-0021 {@code getOrderTree}): the order itself, then every
     * order whose rootOrderId is it, by id (creation order). Every descendant carries the root's id,
     * so one finder covers children and grandchildren alike. Empty when there is no such order or the
     * reader is not entitled to the root's account; descendants of accounts the reader is not
     * entitled to are left out (SPEC-0105).
     */
    @Transactional(readOnly = true)
    public Optional<List<Order>> findTree(String rootOrderId, AccountEntitlement entitlement) {
        return findOrder(rootOrderId, entitlement).map(root -> {
            List<Order> tree = new ArrayList<>();
            tree.add(root);
            repository.findByRootOrderId(rootOrderId).stream()
                    .filter(order -> !rootOrderId.equals(order.getOrderId()))
                    .filter(order -> entitlement.permits(order.getAccount()))
                    .sorted(Comparator.comparing(Order::getId))
                    .forEach(tree::add);
            return tree;
        });
    }

    private Pageable buildPageable(Integer page, Integer size, String sort) {
        int p = page != null && page >= 0 ? page : 0;
        int s = size != null && size > 0 && size <= 500 ? size : 50;
        if (sort == null || sort.isBlank()) {
            return PageRequest.of(p, s, Sort.by(Sort.Direction.DESC, "id"));
        }
        String[] parts = sort.split(";");
        Sort finalSort = Sort.unsorted();
        for (String part : parts) {
            if (part.isBlank()) continue;
            String[] seg = part.split(",");
            String field = seg[0];
            Sort.Direction dir =
                    seg.length > 1
                            ? Sort.Direction.fromOptionalString(seg[1].toUpperCase())
                                    .orElse(Sort.Direction.ASC)
                            : Sort.Direction.ASC;
            Sort next = Sort.by(dir, field);
            finalSort = finalSort.and(next);
        }
        if (finalSort.isUnsorted()) {
            finalSort = Sort.by(Sort.Direction.DESC, "id");
        }
        return PageRequest.of(p, s, finalSort);
    }
}
