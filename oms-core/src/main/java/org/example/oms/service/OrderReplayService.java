package org.example.oms.service;

import java.util.List;
import java.util.Optional;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.oms.model.OrderEvent;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.service.eventlog.OrderSnapshotCodec;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

/**
 * Reconstructs an order from its event log.
 *
 * <p>This is what makes the event log a claim that can be checked rather than an assertion in a
 * document: if replay cannot produce the order, the log is incomplete. It reads the snapshot stored
 * on each event, so reconstruction is a single lookup rather than a fold over deltas — appropriate
 * here because orders are small and every event already records the state it produced.
 *
 * <p>Comparing {@link #replay} against the live {@code orders} row is the cheapest way to detect a
 * path that mutated an order without appending an event.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OrderReplayService {

    private final OrderEventRepository orderEventRepository;
    private final ExecutionRepository executionRepository;
    private final OrderSnapshotCodec snapshotCodec;

    /** The order as it stood after the most recent recorded event. */
    public Optional<Order> replay(String orderId) {
        return replayAt(orderId, Long.MAX_VALUE);
    }

    /**
     * The order as it stood after the given version, decoded through the upcasting codec (SPEC-0111),
     * so its version is the event's even on rows written before SPEC-0027.
     */
    public Optional<Order> replayAt(String orderId, long version) {
        return orderEventRepository
                .findFirstByOrderIdAndVersionLessThanEqualOrderByVersionDesc(orderId, version)
                // A new object each read: the stored snapshot is part of the append-only log and never changes.
                .map(this::decodeWithNotional);
    }

    /**
     * A snapshot written before SPEC-0143 has no running notional and decodes with 0. A filled order
     * then gets it from the executions in force at that version. A later snapshot with 0 and a filled
     * quantity had only fills at price 0, for which the executions give 0 too.
     */
    private Order decodeWithNotional(OrderEvent event) {
        Order order = snapshotCodec.decode(event);
        if (order == null || order.getCumQty() == null || order.getCumQty().signum() == 0 || order.getNotional().signum() != 0) {
            return order;
        }
        return order.toBuilder()
                .notional(executionRepository.notionalInForceAt(event.getOrderId(), event.getVersion()))
                .build();
    }

    /**
     * The order's executions as they stood after the given version: those applied at or before it
     * and not busted or corrected by then (SPEC-0044). With {@link #replayAt} this gives the order
     * and its fills as of any version, from two indexed queries.
     */
    public List<Execution> executionsAt(String orderId, long version) {
        return executionRepository.findInForceAt(orderId, version);
    }

    /** The full ordered history of an order. */
    public List<OrderEvent> history(String orderId) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId);
    }

    /**
     * Checks the log is contiguous from version 1 with no gaps.
     *
     * <p>A gap means a state change was applied to the order without being recorded, which the
     * unique constraint on {@code (order_id, version)} cannot catch on its own.
     */
    public boolean isContiguous(String orderId) {
        List<OrderEvent> events = history(orderId);
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i).getVersion() != i + 1L) {
                return false;
            }
        }
        return true;
    }
}
