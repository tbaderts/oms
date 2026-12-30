package org.omslab.core.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

/**
 * Repository interface for Order entity persistence operations. Extends JpaRepository for CRUD operations
 * and JpaSpecificationExecutor for dynamic query support.
 *
 * <p>Key features:
 * <ul>
 *   <li>Standard CRUD operations via JpaRepository</li>
 *   <li>Dynamic query support via JpaSpecificationExecutor (used by OrderQueryService)</li>
 *   <li>Custom finders: findByOrderId, findLockedByOrderId (row lock for lifecycle commands),
 *       findByRootOrderId and findByParentOrderId (order trees, both lists)</li>
 *   <li>Uniqueness check: existsBySessionIdAndClOrdId</li>
 * </ul>
 *
 * @see <a href="file:///oms-knowledge-base/architecture/concepts/state-store.md">State Store</a>
 * @see <a href="file:///oms-knowledge-base/domain/model/order.md">Order</a>
 */
@Repository
public interface OrderRepository
        extends JpaRepository<Order, Long>, JpaSpecificationExecutor<Order> {

    Optional<Order> findByOrderId(String orderId);

    /**
     * Loads the order under a row lock ({@code SELECT … FOR UPDATE}) held until the transaction ends.
     * Lifecycle commands on one order are serialised by it, so a concurrent duplicate waits, then
     * sees the first copy's committed event and is refused as a duplicate.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Order> findLockedByOrderId(String orderId);

    /**
     * Every order in the tree under this root (children, grandchildren, …). Since SPEC-0022 a root
     * names itself as its root, so the root is in the list too.
     */
    List<Order> findByRootOrderId(String rootOrderId);

    /** The order's direct children. */
    List<Order> findByParentOrderId(String parentOrderId);

    /**
     * The root of the order's tree, without a lock: its own id when it names none (SPEC-0022). An
     * order's root never changes once created, so reading it unlocked is safe; {@code TreeLock} then
     * locks the root before the order.
     */
    @Query("select coalesce(o.rootOrderId, o.orderId) from Order o where o.orderId = :orderId")
    Optional<String> findRootOrderIdByOrderId(@org.springframework.data.repository.query.Param("orderId") String orderId);

    /** How many orders name this one as their parent, for a market order's clOrdId suffix (SPEC-0022). */
    long countByParentOrderId(String parentOrderId);

    /**
     * Whether a child of this order still has open quantity: not yet acknowledged, or live (SPEC-0022).
     * Asked under the tree's root lock.
     */
    @Query("select count(o) > 0 from Order o where o.parentOrderId = :parentOrderId "
            + "and o.state in (org.omslab.common.model.State.NEW, org.omslab.common.model.State.UNACK, "
            + "org.omslab.common.model.State.LIVE)")
    boolean existsOpenChild(@org.springframework.data.repository.query.Param("parentOrderId") String parentOrderId);

    /**
     * The children a client cancel or replace fans out to (SPEC-0023): working, with open quantity, and
     * no cancel or replace of their own pending. Asked under the tree's root lock.
     */
    @Query("select o from Order o where o.parentOrderId = :parentOrderId "
            + "and o.state in (org.omslab.common.model.State.NEW, org.omslab.common.model.State.UNACK, "
            + "org.omslab.common.model.State.LIVE) and o.leavesQty > 0 "
            + "and (o.cancelState is null or o.cancelState not in "
            + "(org.omslab.common.model.CancelState.PCXL, org.omslab.common.model.CancelState.PMOD)) order by o.id")
    List<Order> findOpenChildren(@org.springframework.data.repository.query.Param("parentOrderId") String parentOrderId);

    /**
     * The working children with a cancel or replace of their own pending (PCXL or PMOD), oldest first
     * (SPEC-0023 D9). Asked under the tree's root lock.
     */
    @Query("select o.orderId from Order o where o.parentOrderId = :parentOrderId "
            + "and o.cancelState in (org.omslab.common.model.CancelState.PCXL, org.omslab.common.model.CancelState.PMOD) "
            + "and o.state in (org.omslab.common.model.State.NEW, org.omslab.common.model.State.UNACK, "
            + "org.omslab.common.model.State.LIVE) order by o.id")
    List<String> findPendingChildIds(@org.springframework.data.repository.query.Param("parentOrderId") String parentOrderId);

    /**
     * Whether a child that is still working refused a replace after the client order's event with this
     * version (SPEC-0023 D12): a child filled in full counts as answered, whatever the venue says later.
     *
     * <p>Reads the client order's own CHILD_REPLACE_REJ events, so both versions are of one order. Event
     * ids do not follow commit order across instances (SPEC-0188). Asked under the tree's root lock.
     */
    @Query("select count(e) > 0 from OrderEvent e, Order o where e.orderId = :clientOrderId "
            + "and e.event = org.omslab.core.model.Event.CHILD_REPLACE_REJ and e.version > :requestVersion "
            + "and o.orderId = e.causedByOrderId and o.state in (org.omslab.common.model.State.NEW, "
            + "org.omslab.common.model.State.UNACK, org.omslab.common.model.State.LIVE)")
    boolean existsOpenChildRefusedReplaceSince(
            @org.springframework.data.repository.query.Param("clientOrderId") String clientOrderId,
            @org.springframework.data.repository.query.Param("requestVersion") long requestVersion);

    /**
     * Whether a child still owes the venue's answer to a request in this cancel state (PCXL or PMOD):
     * working and in that cancel state (SPEC-0023). Asked under the tree's root lock.
     */
    @Query("select count(o) > 0 from Order o where o.parentOrderId = :parentOrderId and o.cancelState = :cancelState "
            + "and o.state in (org.omslab.common.model.State.NEW, org.omslab.common.model.State.UNACK, "
            + "org.omslab.common.model.State.LIVE)")
    boolean existsPendingChild(
            @org.springframework.data.repository.query.Param("parentOrderId") String parentOrderId,
            @org.springframework.data.repository.query.Param("cancelState") org.omslab.common.model.CancelState cancelState);

    /**
     * The quantity the children's pending replaces would add to what is placed (SPEC-0023): reserved
     * against the client order's unplaced quantity until the venue answers. Zero when none.
     */
    @Query("select coalesce(sum(o.pendingOrderQty - o.orderQty), 0) from Order o where o.parentOrderId = :parentOrderId "
            + "and o.cancelState = org.omslab.common.model.CancelState.PMOD and o.pendingOrderQty > o.orderQty")
    java.math.BigDecimal sumPendingIncreases(@org.springframework.data.repository.query.Param("parentOrderId") String parentOrderId);

    boolean existsBySessionIdAndClOrdId(String sessionId, String clOrdId);

    /**
     * The account's open exposure for the pre-trade limits (SPEC-0103): the gross notional of its open
     * orders' remaining quantity, {@code leavesQty × check price}, buys and sells added. Open is NEW,
     * UNACK or LIVE. The check price is {@code price} for LIMIT and STOP_LIMIT, {@code stopPx} for STOP
     * and the stored {@code referencePx} otherwise (null before SPEC-0103, so such an order adds
     * nothing). A market order placed from a client order is left out: the client order's own
     * {@code leavesQty} already counts it. Zero when there is none. Read under the account's limit lock.
     */
    @Query("select coalesce(sum(o.leavesQty * case "
            + "when o.ordType in (org.omslab.common.model.OrdType.LIMIT, org.omslab.common.model.OrdType.STOP_LIMIT) then o.price "
            + "when o.ordType = org.omslab.common.model.OrdType.STOP then o.stopPx "
            + "else o.referencePx end), 0) "
            + "from Order o where o.account = :account "
            + "and o.state in (org.omslab.common.model.State.NEW, org.omslab.common.model.State.UNACK, "
            + "org.omslab.common.model.State.LIVE) "
            + "and not exists (select p.id from Order p where p.orderId = o.parentOrderId "
            + "and p.leg = org.omslab.common.model.Leg.CLI)")
    java.math.BigDecimal sumOpenExposure(@org.springframework.data.repository.query.Param("account") String account);

    /** Orders currently in this state (SPEC-0038). */
    long countByState(State state);

    /** The number of orders in one state: a row of {@link #countGroupedByState}. */
    interface StateCount {
        State getState();

        long getOrders();
    }

    /** Orders per state in one grouped query, for the orders-by-state gauge (SPEC-0139); a state with none is absent. */
    @Query("select o.state as state, count(o) as orders from Order o group by o.state")
    List<StateCount> countGroupedByState();

    /**
     * An order due to expire, with what its expiry text needs to say why (SPEC-0093) and what names
     * its venue (SPEC-0104: exDestination, else securityExchange).
     */
    record DueOrder(String orderId, org.omslab.common.model.TimeInForce timeInForce, Instant expireTime,
            String exDestination, String securityExchange) {

        /** A due order whose venue is not known: the default venue's. */
        public DueOrder(String orderId, org.omslab.common.model.TimeInForce timeInForce, Instant expireTime) {
            this(orderId, timeInForce, expireTime, null, null);
        }
    }

    /**
     * The venue an order names, as compared with a MIC (SPEC-0104): its exDestination, else its
     * securityExchange, trimmed and upper case; null when it names none. The same rule as
     * {@code VenueResolver}.
     */
    String VENUE = "upper(trim(coalesce(nullif(trim(o.exDestination), ''), nullif(trim(o.securityExchange), ''))))";
    /** The orders of a venue other than the default: those that name it. */
    String AT_VENUE = " and " + VENUE + " = :venue";
    /** The orders of the default venue when other venues exist: those that name none of the others. */
    String OUTSIDE_VENUES = " and (" + VENUE + " is null or " + VENUE + " not in :others)";

    String FIND_DUE = "select new org.omslab.core.repository.OrderRepository$DueOrder(o.orderId, o.timeInForce, "
            + "o.expireTime, o.exDestination, o.securityExchange) "
            + "from Order o where o.state in :states and (o.expireTime <= :t or o.expireTime is null "
            + "or o.timeInForce = org.omslab.common.model.TimeInForce.GOOD_TILL_CANCEL)";
    String FIND_EXPIRED_BY = "select o.orderId from Order o where o.state = org.omslab.common.model.State.EXP "
            + "and o.expireTime <= :cutoff";
    String FIND_UNCHANGED_SINCE = "select o.orderId from Order o where o.state in :states and not exists "
            + "(select e.id from OrderEvent e where e.orderId = o.orderId and e.timeStamp >= :cutoff)";
    String BY_ID = " order by o.id";

    /**
     * Orders in these states that are due by {@code t} (SPEC-0093): their expire time is at or before
     * it, they have none (orders from before SPEC-0089 and GTD orders without one), or they are
     * GOOD_TILL_CANCEL, which is no longer supported.
     */
    @Query(FIND_DUE + BY_ID)
    List<DueOrder> findDue(Collection<State> states, Instant t);

    /** {@link #findDue}, of the orders that name this venue (SPEC-0104). */
    @Query(FIND_DUE + AT_VENUE + BY_ID)
    List<DueOrder> findDueAt(Collection<State> states, Instant t, String venue);

    /** {@link #findDue}, of the orders that name none of these venues (SPEC-0104). */
    @Query(FIND_DUE + OUTSIDE_VENUES + BY_ID)
    List<DueOrder> findDueOutside(Collection<State> states, Instant t, Collection<String> others);

    /**
     * Expired orders whose expire time is at or before the cutoff (SPEC-0089 design D5): end of day
     * closes them even when the expiry poll got to them a moment after the cutoff.
     */
    @Query(FIND_EXPIRED_BY + BY_ID)
    List<String> findIdsExpiredBy(Instant cutoff);

    /** {@link #findIdsExpiredBy}, of the orders that name this venue (SPEC-0104). */
    @Query(FIND_EXPIRED_BY + AT_VENUE + BY_ID)
    List<String> findIdsExpiredByAt(Instant cutoff, String venue);

    /** {@link #findIdsExpiredBy}, of the orders that name none of these venues (SPEC-0104). */
    @Query(FIND_EXPIRED_BY + OUTSIDE_VENUES + BY_ID)
    List<String> findIdsExpiredByOutside(Instant cutoff, Collection<String> others);

    /**
     * Orders in these states with no event at or after the cutoff: finished before it (SPEC-0029,
     * the end-of-day close).
     */
    @Query(FIND_UNCHANGED_SINCE + BY_ID)
    List<String> findIdsUnchangedSince(Collection<State> states, Instant cutoff);

    /** {@link #findIdsUnchangedSince}, of the orders that name this venue (SPEC-0104). */
    @Query(FIND_UNCHANGED_SINCE + AT_VENUE + BY_ID)
    List<String> findIdsUnchangedSinceAt(Collection<State> states, Instant cutoff, String venue);

    /** {@link #findIdsUnchangedSince}, of the orders that name none of these venues (SPEC-0104). */
    @Query(FIND_UNCHANGED_SINCE + OUTSIDE_VENUES + BY_ID)
    List<String> findIdsUnchangedSinceOutside(Collection<State> states, Instant cutoff, Collection<String> others);
}
