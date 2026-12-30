package org.omslab.archfixtures.repository;

import org.omslab.core.model.OrderEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** SPEC-0188 fixture: a JPQL query that compares order event ids (P-08). Outside the scanned packages. */
public interface P08EventIdQueryFixture extends JpaRepository<OrderEvent, Long> {

    @Query("select count(e) > 0 from OrderEvent e where e.orderId = :orderId and e.id > :afterId")
    boolean existsAfter(String orderId, Long afterId);
}
