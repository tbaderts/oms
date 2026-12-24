package org.example.oms.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.example.common.model.Execution;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface ExecutionRepository
        extends JpaRepository<Execution, Long>, JpaSpecificationExecutor<Execution> {

    /**
     * Idempotency check for redelivered execution reports. Kafka delivery is at-least-once, so the
     * same fill can arrive twice; without this it would be applied twice and double-count cumQty.
     */
    boolean existsByOrderIdAndExecId(String orderId, String execId);

    /** The order's execution with this execId, the venue's id, unique per order. */
    Optional<Execution> findByOrderIdAndExecId(String orderId, String execId);

    /**
     * The executions these keys name, for a batch of pointer outbox rows (SPEC-0142): element i of
     * both arrays forms one key. A key without an execution has none in the result.
     */
    @Query(nativeQuery = true, value = """
            SELECT x.* FROM executions x
            JOIN unnest(cast(:orderIds AS text[]), cast(:execIds AS text[])) AS k(order_id, execid)
              ON x.order_id = k.order_id AND x.execid = k.execid""")
    List<Execution> findByOrderIdsAndExecIds(@Param("orderIds") String[] orderIds, @Param("execIds") String[] execIds);

    /**
     * Sum of lastQty × lastPx over the order's applied fills, zero when it has none: the numerator
     * of the order's average price (SPEC-0041). A busted or corrected fill no longer counts (SPEC-0044).
     */
    @Query("select coalesce(sum(e.lastQty * e.lastPx), 0) from Execution e"
            + " where e.orderId = :orderId and e.status = org.example.common.model.ExecutionStatus.APPLIED")
    BigDecimal sumNotionalByOrderId(@Param("orderId") String orderId);

    /**
     * Sum of lastQty × lastPx over the applied fills of every order in the tree, zero when there are
     * none: the numerator of a client order's average price, since its market orders hold its fills
     * (SPEC-0022). At depth two the tree's fills are exactly the client order's market orders' fills.
     */
    @Query("select coalesce(sum(e.lastQty * e.lastPx), 0) from Execution e"
            + " where e.rootOrderId = :rootOrderId and e.status = org.example.common.model.ExecutionStatus.APPLIED")
    BigDecimal sumNotionalByRootOrderId(@Param("rootOrderId") String rootOrderId);

    /**
     * The order's executions in force at an event version: applied at or before it, and not busted or
     * corrected by then, in the order they were applied (SPEC-0044).
     */
    @Query("select e from Execution e where e.orderId = :orderId and e.orderVersion <= :version"
            + " and (e.bustedAtVersion is null or e.bustedAtVersion > :version) order by e.orderVersion")
    List<Execution> findInForceAt(@Param("orderId") String orderId, @Param("version") long version);
}
