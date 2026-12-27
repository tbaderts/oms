package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.repository.OrderRepository;
import org.example.oms.security.AccountEntitlement;
import org.example.oms.service.ExecutionQueryService;
import org.example.oms.service.OrderQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

/**
 * SPEC-0173: a search reads its rows and its count with two statements, and both must see the same data.
 * The streaming service reads on while the count is higher than the rows it got, so a row that leaves
 * the result between the two statements would end the snapshot before its last page.
 */
class SearchConsistencyIntegrationTest extends AbstractKafkaOffIntegrationTest {

    @Autowired OrderRepository orderRepository;
    @Autowired ExecutionRepository executionRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;

    private final String symbol = "S" + UUID.randomUUID().toString().substring(0, 8);
    private final Map<String, List<String>> filter = Map.of("symbol", List.of(symbol));

    @Test
    void anOrderLeavingBetweenTheRowsAndTheCountIsStillCounted() {
        for (int i = 0; i < 3; i++) {
            orderRepository.save(Order.builder().orderId(symbol + i).symbol(symbol).build());
        }
        OrderQueryService service = transactional(new OrderQueryService(changingBeforeTheCount(OrderRepository.class,
                orderRepository, "update orders set symbol = 'GONE' where order_id = ?", symbol + 2)));

        Page<Order> page = service.search(filter, 0, 2, null, AccountEntitlement.ALL).orders();

        assertEquals(List.of(symbol + 2, symbol + 1), page.map(Order::getOrderId).toList());
        assertEquals(3, page.getTotalElements(), "one more to read");
        assertEquals(2, service.search(filter, 0, 1, null, AccountEntitlement.ALL).orders().getTotalElements());
    }

    @Test
    void aFillLeavingBetweenTheRowsAndTheCountIsStillCounted() {
        for (int i = 0; i < 3; i++) {
            executionRepository.save(Execution.builder().orderId(symbol).execId(symbol + i).symbol(symbol).build());
        }
        ExecutionQueryService service = transactional(new ExecutionQueryService(changingBeforeTheCount(
                ExecutionRepository.class, executionRepository, "update executions set symbol = 'GONE' where execid = ?", symbol + 2)));

        Page<Execution> page = service.search(filter, 0, 2, null, AccountEntitlement.ALL);

        assertEquals(List.of(symbol + 2, symbol + 1), page.map(Execution::getExecId).toList());
        assertEquals(3, page.getTotalElements(), "one more to read");
        assertEquals(2, service.search(filter, 0, 1, null, AccountEntitlement.ALL).getTotalElements());
    }

    /** The service in the transactions its annotations ask for, as the application runs it. */
    @SuppressWarnings("unchecked")
    private <S> S transactional(S service) {
        ProxyFactory factory = new ProxyFactory(service);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(transactionManager, new AnnotationTransactionAttributeSource()));
        return (S) factory.getProxy();
    }

    /**
     * The repository, with an update that another connection commits after the first search has read its rows.
     * Spring Data asks the specification for a predicate once for the rows and then once for the count.
     */
    private <R> R changingBeforeTheCount(Class<R> type, R repository, String update, String id) {
        AtomicInteger asked = new AtomicInteger();
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if (method.getName().equals("findAll") && args != null && args[0] instanceof Specification<?> given) {
                args[0] = beforeTheCount(given, asked, () -> assertEquals(1, jdbc.update(update, id)));
            }
            try {
                return method.invoke(repository, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }));
    }

    private static <T> Specification<T> beforeTheCount(Specification<T> given, AtomicInteger asked, Runnable change) {
        return (root, query, cb) -> {
            if (asked.incrementAndGet() == 2) {
                CompletableFuture.runAsync(change).join();
            }
            return given.toPredicate(root, query, cb);
        };
    }
}
