package org.omslab.archfixtures.repository;

import java.util.Optional;

import org.omslab.core.model.OrderEvent;
import org.springframework.data.jpa.repository.JpaRepository;

/** SPEC-0188 fixture: a derived query that sorts order events by id (P-08). */
public interface P08EventIdSortFixture extends JpaRepository<OrderEvent, Long> {

    Optional<OrderEvent> findTopByOrderIdOrderByIdDesc(String orderId);
}
