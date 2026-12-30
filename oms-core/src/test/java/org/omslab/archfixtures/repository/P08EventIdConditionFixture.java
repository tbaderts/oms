package org.omslab.archfixtures.repository;

import org.omslab.core.model.OrderEvent;
import org.springframework.data.jpa.repository.JpaRepository;

/** SPEC-0188 fixture: a derived query with a condition on the order event id (P-08). */
public interface P08EventIdConditionFixture extends JpaRepository<OrderEvent, Long> {

    boolean existsByOrderIdAndIdGreaterThan(String orderId, Long id);
}
