package org.omslab.core.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.omslab.common.model.Execution;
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
     * Sum of lastQty × lastPx over the order's applied fills, zero when it has none. A busted or
     * corrected fill no longer counts (SPEC-0044). For the reconciler, which checks the order's running
     * notional with it; the fill path keeps that notional instead of summing (SPEC-0143).
     */
    @Query("select coalesce(sum(e.lastQty * e.lastPx), 0) from Execution e"
            + " where e.orderId = :orderId and e.status = org.omslab.common.model.ExecutionStatus.APPLIED")
    BigDecimal sumNotionalByOrderId(@Param("orderId") String orderId);

    /**
     * Sum of lastQty × lastPx over the applied fills of every order in the tree, zero when there are
     * none: a client order's notional, since its market orders hold its fills (SPEC-0022). For the
     * reconciler too. At depth two the tree's fills are exactly the client order's market orders' fills.
     */
    @Query("select coalesce(sum(e.lastQty * e.lastPx), 0) from Execution e"
            + " where e.rootOrderId = :rootOrderId and e.status = org.omslab.common.model.ExecutionStatus.APPLIED")
    BigDecimal sumNotionalByRootOrderId(@Param("rootOrderId") String rootOrderId);

    /**
     * The order's executions in force at a version of the order: applied at or before it, and not busted or
     * corrected by then, in the order they were applied (SPEC-0044).
     */
    @Query("select e from Execution e where e.orderId = :orderId and e.appliedAtOrderVersion <= :version"
            + " and (e.reversedAtOrderVersion is null or e.reversedAtOrderVersion > :version) order by e.appliedAtOrderVersion")
    List<Execution> findInForceAt(@Param("orderId") String orderId, @Param("version") long version);

    /**
     * Sum of lastQty × lastPx over the executions in force at a version of the order, zero when there are
     * none (SPEC-0143): the order's own, as {@link #findInForceAt} reads them, and for a client order
     * those of its market orders. A market order counts as of its latest version that the client's
     * events up to there name as their cause, which is the state the client reflects. A fill from before
     * changelog 011 whose version could not be told ({@code applied_at_order_version} null) counts, as it does in
     * the backfill.
     */
    @Query(nativeQuery = true, value = """
            SELECT coalesce(sum(x.last_qty * x.last_px), 0)
            FROM (SELECT cast(:orderId AS text) AS order_id, cast(:version AS bigint) AS v
                  UNION ALL
                  SELECT e.caused_by_order_id, max(e.caused_by_order_version)
                  FROM order_events e
                  WHERE e.order_id = :orderId AND e.version <= :version AND e.caused_by_order_id IS NOT NULL
                  GROUP BY e.caused_by_order_id) k
            JOIN executions x ON x.order_id = k.order_id AND (x.applied_at_order_version IS NULL OR x.applied_at_order_version <= k.v)
             AND (x.reversed_at_order_version IS NULL OR x.reversed_at_order_version > k.v)""")
    BigDecimal notionalInForceAt(@Param("orderId") String orderId, @Param("version") long version);
}
