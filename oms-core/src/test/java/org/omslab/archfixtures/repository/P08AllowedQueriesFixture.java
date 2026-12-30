package org.omslab.archfixtures.repository;

import java.util.List;
import java.util.Optional;

import org.omslab.core.model.OrderEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** SPEC-0188 fixture: queries P-08 allows: by version, selecting an event id, and by the id of an order. */
public interface P08AllowedQueriesFixture extends JpaRepository<OrderEvent, Long> {

    Optional<OrderEvent> findTopByOrderIdAndVersionGreaterThanOrderByVersionDesc(String orderId, long version);

    @Query("select o.orderId from Order o where o.id > :id and not exists "
            + "(select e.id from OrderEvent e where e.orderId = o.orderId and e.version > :version) order by o.id")
    List<String> findOrderIdsWithoutEventsAfter(Long id, long version);

    @Query(nativeQuery = true, value = "SELECT order_id FROM order_events WHERE root_order_id = :rootOrderId ORDER BY version")
    List<String> findOrderIds(String rootOrderId);
}
