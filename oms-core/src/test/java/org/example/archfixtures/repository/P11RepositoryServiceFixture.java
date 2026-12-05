package org.example.archfixtures.repository;

import org.example.common.model.Order;
import org.example.oms.service.OrderQueryService;
import org.springframework.data.jpa.repository.JpaRepository;

/** SPEC-0109 fixture: a repository that depends on a service (P-11). Outside the scanned packages. */
public interface P11RepositoryServiceFixture extends JpaRepository<Order, Long> {

    default String describe(OrderQueryService service) {
        return String.valueOf(service);
    }
}
