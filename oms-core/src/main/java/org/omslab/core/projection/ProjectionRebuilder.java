package org.omslab.core.projection;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.service.eventlog.OrderSnapshotCodec;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;

/**
 * Rebuilds a projection from the event log (SPEC-0020): re-runs it for every applied fill, from the
 * fill event's order snapshot and the matching {@code executions} row, upserting rows in place, then
 * deletes the rows no fill reproduced. Rows keep their ids, so the archive replica (SPEC-0052) receives
 * the rebuild as updates.
 *
 * <p>Runs in one transaction that locks the projection's table, so fills arriving meanwhile
 * cannot interleave with it: they wait up to the lock timeout, then fail and are retried. It stages and publishes nothing: the messages a
 * projection returns are discarded.
 *
 * <p>A fill event is matched to its execution by {@code order_events.exec_id} (SPEC-0044). Fills
 * recorded before that column existed were backfilled by the migration, from the stored command or,
 * for REST fills from before SPEC-0018, by position; a fill event still without one fails the
 * rebuild rather than guessing.
 */
@Service
@Slf4j
public class ProjectionRebuilder {

    private static final Set<Event> FILL_EVENTS = Set.of(Event.PARTIAL_FILL, Event.FILL);
    /** Busts, whacks and corrections re-project their execution record too (SPEC-0030). */
    private static final Set<Event> REVERSAL_EVENTS = Set.of(Event.EXEC_BUST, Event.EXEC_WHACK, Event.EXEC_CORRECT);

    private final Map<String, Projection> projections;
    private final OrderEventRepository orderEventRepository;
    private final ExecutionRepository executionRepository;
    private final EntityManager entityManager;
    private final MeterRegistry meterRegistry;
    private final OrderSnapshotCodec snapshotCodec;

    public ProjectionRebuilder(
            List<Projection> projections,
            OrderEventRepository orderEventRepository,
            ExecutionRepository executionRepository,
            EntityManager entityManager,
            MeterRegistry meterRegistry,
            OrderSnapshotCodec snapshotCodec) {
        this.snapshotCodec = snapshotCodec;
        this.projections = projections.stream().collect(Collectors.toMap(Projection::name, p -> p));
        this.orderEventRepository = orderEventRepository;
        this.executionRepository = executionRepository;
        this.entityManager = entityManager;
        this.meterRegistry = meterRegistry;
    }

    public boolean exists(String name) {
        return projections.containsKey(name);
    }

    /**
     * @return the number of rows the projection holds afterwards: one per execution projected; a bust
     *     re-projects its execution's row, so it is counted once (SPEC-0030)
     * @throws IllegalArgumentException for an unknown projection
     * @throws IllegalStateException when a fill event has no matching execution (nothing is changed)
     */
    @Transactional
    public int rebuild(String name) {
        Projection projection = projections.get(name);
        if (projection == null) {
            throw new IllegalArgumentException("Unknown projection: " + name);
        }
        log.info("Rebuilding projection {}", name);
        Timer.Sample sample = Timer.start(meterRegistry);

        // The table comes from a registered bean's constant, never from the request, so it is safe in SQL.
        entityManager.createNativeQuery("LOCK TABLE " + projection.table() + " IN EXCLUSIVE MODE").executeUpdate();
        // The rebuild reads whole tables, so the pool's statement limit (SPEC-0136) does not apply to it.
        // For this transaction only, and after the lock: waiting for the table keeps its limit.
        entityManager.createNativeQuery("SET LOCAL statement_timeout = 0").executeUpdate();

        Map<String, List<OrderEvent>> fillEventsByOrder = orderEventRepository
                .findAll(Sort.by("orderId", "version"))
                .stream()
                .filter(e -> FILL_EVENTS.contains(e.getEvent()) || REVERSAL_EVENTS.contains(e.getEvent()))
                // A client order's fill events record its market orders' fills (SPEC-0022): they name
                // the market order's event that caused them and have no execution of their own. The
                // market order's own fill event projects that fill.
                .filter(e -> e.getCausedByOrderId() == null)
                .collect(Collectors.groupingBy(OrderEvent::getOrderId, LinkedHashMap::new, Collectors.toList()));
        Map<String, List<Execution>> executionsByOrder = executionRepository
                .findAll(Sort.by("id"))
                .stream()
                .collect(Collectors.groupingBy(Execution::getOrderId));

        int rows = 0;
        Set<Projection.Fill> projected = new HashSet<>();
        for (Map.Entry<String, List<OrderEvent>> order : fillEventsByOrder.entrySet()) {
            List<Execution> executions = executionsByOrder.getOrDefault(order.getKey(), List.of());
            List<OrderEvent> fills = order.getValue();
            for (OrderEvent fill : fills) {
                // Through the upcasting codec (SPEC-0111); a row of a newer schema version fails the
                // rebuild, which rolls back.
                Order snapshot = snapshotCodec.decode(fill);
                Execution execution = REVERSAL_EVENTS.contains(fill.getEvent())
                        ? reversalRecord(fill, snapshot, executions)
                        : match(fill, executions);
                projection.project(new ProjectionContext(
                        snapshot, execution, fill.getVersion(), fill.getTransaction(), fill.getTimeStamp()));
                projected.add(new Projection.Fill(order.getKey(), execution.getExecId()));
                rows++;
            }
        }
        // In place, not emptied first: rows keep their ids, so the rebuild replicates (SPEC-0052).
        projection.retainOnly(projected);

        long nanos = sample.stop(meterRegistry.timer("oms.projection.rebuild", "projection", name));
        log.info("Rebuilt projection {}: {} rows from {} events of {} orders in {} ms", name, projected.size(), rows, fillEventsByOrder.size(), nanos / 1_000_000);
        return projected.size();
    }

    /**
     * The execution record a bust, whack or correction projected live (SPEC-0030): for a bust or whack the
     * execution taken off, as ExecType H naming itself, with the order's quantities after the event; for a
     * correction the correcting execution, which refers to the corrected one and was applied at this version.
     */
    private static Execution reversalRecord(OrderEvent event, Order snapshot, List<Execution> executions) {
        if (event.getEvent() == Event.EXEC_CORRECT) {
            return executions.stream()
                    .filter(e -> event.getExecId() != null && event.getExecId().equals(e.getExecRefId())
                            && e.getOrderVersion() != null && e.getOrderVersion() == event.getVersion())
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(String.format(
                            "No correcting execution for event v%d of order %s (execRefId %s)",
                            event.getVersion(), event.getOrderId(), event.getExecId())));
        }
        Execution taken = match(event, executions);
        return taken.toBuilder()
                .execType("H")
                .execRefId(taken.getExecId())
                .cumQty(snapshot.getCumQty())
                .leavesQty(snapshot.getLeavesQty())
                .avgPx(snapshot.getAvgPx())
                .build();
    }

    private static Execution match(OrderEvent fill, List<Execution> executions) {
        String execId = fill.getExecId();
        if (execId == null) {
            throw new IllegalStateException(String.format(
                    "Fill event v%d of order %s names no execution (exec_id is null)", fill.getVersion(), fill.getOrderId()));
        }
        return executions.stream()
                .filter(e -> execId.equals(e.getExecId()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(String.format(
                        "No execution for fill event v%d of order %s (execId %s)", fill.getVersion(), fill.getOrderId(), execId)));
    }
}
