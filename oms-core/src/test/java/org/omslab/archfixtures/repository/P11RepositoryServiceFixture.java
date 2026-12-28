package org.omslab.archfixtures.repository;

import org.omslab.common.model.Order;
import org.omslab.core.service.OrderQueryService;
import org.springframework.data.jpa.repository.JpaRepository;

/** SPEC-0109 fixture: a repository that depends on a service (P-11). Outside the scanned packages. */
public interface P11RepositoryServiceFixture extends JpaRepository<Order, Long> {

    default String describe(OrderQueryService service) {
        return String.valueOf(service);
    }
}
