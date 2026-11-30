package org.example.oms.repository;

import java.util.List;
import java.util.Optional;

import org.example.oms.model.OrderEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface OrderEventRepository extends JpaRepository<OrderEvent, Long> {

    /** The order's latest event of this kind, e.g. a client order's pending replace request (SPEC-0023). */
    Optional<OrderEvent> findTopByOrderIdAndEventOrderByVersionDesc(String orderId, org.example.oms.model.Event event);

    /**
     * Whether any order of the tree recorded this kind of event after the event with this id: whether a
     * market order refused a client order's replace since the client asked for it (SPEC-0023). Served
     * by the (root_order_id, id) index.
     */
    boolean existsByRootOrderIdAndEventAndIdGreaterThan(String rootOrderId, org.example.oms.model.Event event, Long id);

    List<OrderEvent> findByOrderIdOrderByVersionAsc(String orderId);

    /** One event of an order, by the unique {@code (order_id, version)}; read back for a pointer outbox row (SPEC-0047). */
    Optional<OrderEvent> findByOrderIdAndVersion(String orderId, long version);

    /** The entries about one execution of the order, in version order (SPEC-0044). */
    List<OrderEvent> findByOrderIdAndExecIdOrderByVersionAsc(String orderId, String execId);

    /** Whether the order has already applied a command with this commandId. */
    boolean existsByOrderIdAndCommandId(String orderId, String commandId);

    /** The latest event at or below a target version — the basis for replay. */
    Optional<OrderEvent> findFirstByOrderIdAndVersionLessThanEqualOrderByVersionDesc(
            String orderId, long version);
}
