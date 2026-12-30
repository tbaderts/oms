package org.omslab.archfixtures.repository;

import org.omslab.common.model.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** SPEC-0188 fixture: a native query, without an alias, that sorts order events by id (P-08). */
public interface P08EventIdNativeQueryFixture extends JpaRepository<Order, Long> {

    @Query(nativeQuery = true, value = "SELECT version FROM order_events WHERE order_id = :orderId ORDER BY time_stamp, id DESC LIMIT 1")
    Long latestVersion(String orderId);
}
