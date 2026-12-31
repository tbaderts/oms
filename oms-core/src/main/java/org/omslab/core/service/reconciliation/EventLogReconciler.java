package org.omslab.core.service.reconciliation;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import org.omslab.common.model.Leg;
import org.omslab.common.model.Order;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.OrderChanges;
import org.omslab.core.service.OrderReplayService;
import org.omslab.core.service.command.LoadedOrders;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.leadership.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Checks at runtime that the event log agrees with the order state (SPEC-0049, policy P-05).
 *
 * <p>Every {@code oms.reconciliation.interval-ms} (default 5 minutes), on the scheduler leader only
 * (SPEC-0048), it checks the versions of every order that got an event since the last run
 * ({@link EventLogCoverageCheck}, SPEC-0147). Then it samples the {@code oms.reconciliation.recent}
 * orders with the newest events (default 50) and {@code oms.reconciliation.random} orders from a random starting id (default 10).
 * For each it checks, in one read-only snapshot:
 * <ul>
 *   <li><b>consistency</b>: the {@code orders} row equals the latest event's snapshot
 *       ({@link OrderReplayService#replay}). Instants are compared to the microsecond, the
 *       precision Postgres stores, since a snapshot keeps the nanoseconds of the clock;</li>
 *   <li><b>notional</b>: the row's running notional equals the sum over its applied executions
 *       (SPEC-0143); a difference counts as an inconsistency. Left out for a client order with
 *       archived market orders;</li>
 *   <li><b>contiguity</b>: the versions run from 1 with no gap.</li>
 * </ul>
 *
 * <p>The gauges {@code oms.event_log.inconsistent} and {@code oms.event_log.gaps} hold the orders the
 * latest run found by either check, and 0 on an instance that does not lead;
 * {@code oms.event_log.covered} and {@code oms.event_log.sampled} count the orders checked. Findings are
 * logged at WARN with the order id, those of the first check up to
 * {@code oms.reconciliation.coverage.max-logged} per run. It reports and never repairs.
 */
@Component
@Slf4j
public class EventLogReconciler {

    /**
     * What one run found.
     *
     * @param covered orders checked by {@link EventLogCoverageCheck}
     * @param sampled orders compared with their latest snapshot
     */
    public record Result(int covered, int sampled, List<String> inconsistent, List<String> gaps) {}

    private final OrderRepository orderRepository;
    private final ExecutionRepository executionRepository;
    private final OrderReplayService orderReplayService;
    private final Leadership leadership;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate snapshot;
    private final EventLogCoverageCheck coverage;
    private final boolean enabled;
    private final int recent;
    private final int random;
    private final int maxLogged;
    private final AtomicInteger inconsistentGauge = new AtomicInteger();
    private final AtomicInteger gapsGauge = new AtomicInteger();
    private final Counter covered;
    private final Counter sampled;

    public EventLogReconciler(
            OrderRepository orderRepository,
            ExecutionRepository executionRepository,
            OrderReplayService orderReplayService,
            Leadership leadership,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            MeterRegistry meterRegistry,
            EventLogCoverageCheck coverage,
            @Value("${oms.reconciliation.enabled:true}") boolean enabled,
            @Value("${oms.reconciliation.recent:50}") int recent,
            @Value("${oms.reconciliation.random:10}") int random,
            @Value("${oms.reconciliation.coverage.max-logged:20}") int maxLogged) {
        this.orderRepository = orderRepository;
        this.executionRepository = executionRepository;
        this.orderReplayService = orderReplayService;
        this.leadership = leadership;
        this.jdbc = jdbc;
        this.snapshot = new TransactionTemplate(transactionManager);
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.coverage = coverage;
        this.enabled = enabled;
        this.recent = recent;
        this.random = random;
        this.maxLogged = maxLogged;
        meterRegistry.gauge("oms.event_log.inconsistent", inconsistentGauge);
        meterRegistry.gauge("oms.event_log.gaps", gapsGauge);
        this.covered = Counter.builder("oms.event_log.covered")
                .description("Orders whose versions the event-log reconciler checked on this instance")
                .register(meterRegistry);
        this.sampled = Counter.builder("oms.event_log.sampled")
                .description("Orders checked by the event-log reconciler on this instance")
                .register(meterRegistry);
    }

    @Scheduled(
            fixedDelayString = "${oms.reconciliation.interval-ms:300000}",
            initialDelayString = "${oms.reconciliation.initial-delay-ms:60000}")
    void scheduled() {
        if (!enabled) {
            return;
        }
        if (!leadership.holds(Role.SCHEDULER)) {
            // What this instance found while it led is the new leader's to report.
            inconsistentGauge.set(0);
            gapsGauge.set(0);
            coverage.reset();
            return;
        }
        try {
            reconcile();
        } catch (RuntimeException e) {
            log.error("Event-log reconciliation failed: {}", e.toString(), e);
        }
    }

    /**
     * One run: checks the changed orders, then a sample, sets the gauges and returns what it found. When a
     * part fails, the rest is still checked and reported before the failure is thrown.
     */
    public Result reconcile() {
        EventLogCoverageCheck.Coverage changed = coverage.run();
        covered.increment(changed.covered());
        Set<String> inconsistent = new LinkedHashSet<>();
        Set<String> gaps = new LinkedHashSet<>();
        for (EventLogCoverageCheck.Finding finding : changed.findings()) {
            if (finding.inconsistent()) {
                inconsistent.add(finding.orderId());
            }
            if (finding.gap()) {
                gaps.add(finding.orderId());
            }
        }
        logFindings(changed.findings());

        RuntimeException failure = changed.failure();
        int sample = 0;
        try {
            sample = sample(inconsistent, gaps);
        } catch (RuntimeException e) {
            if (failure == null) {
                failure = e;
            } else {
                failure.addSuppressed(e);
            }
        }
        if (failure != null) {
            // Not everything was checked: that can add findings, but not clear the last run's.
            inconsistentGauge.accumulateAndGet(inconsistent.size(), Math::max);
            gapsGauge.accumulateAndGet(gaps.size(), Math::max);
            throw failure;
        }
        inconsistentGauge.set(inconsistent.size());
        gapsGauge.set(gaps.size());
        log.info("Event-log reconciliation: {} orders covered, {} sampled, {} inconsistent, {} with gaps",
                changed.covered(), sample, inconsistent.size(), gaps.size());
        return new Result(changed.covered(), sample, List.copyOf(inconsistent), List.copyOf(gaps));
    }

    /** One line per finding, an order with both kinds has two; at most {@code maxLogged} of them. */
    private void logFindings(List<EventLogCoverageCheck.Finding> findings) {
        int total = 0;
        for (EventLogCoverageCheck.Finding finding : findings) {
            if (finding.inconsistent() && total++ < maxLogged) {
                log.warn("Event log inconsistent for order {}: orderVersion={} highestVersion={} keys={}",
                        finding.orderId(), finding.orderVersion(), finding.highestVersion(), finding.keys());
            }
            if (finding.gap() && total++ < maxLogged) {
                log.warn("Event log gap for order {}: orderVersion={} highestVersion={} keys={}",
                        finding.orderId(), finding.orderVersion(), finding.highestVersion(), finding.keys());
            }
        }
        if (total > maxLogged) {
            log.warn("Event-log reconciliation: {} more findings not logged ({} in total)", total - maxLogged, total);
        }
    }

    /** Compares some orders with their latest snapshot, adds what it finds, and returns how many it compared. */
    private int sample(Set<String> inconsistent, Set<String> gaps) {
        Set<String> orderIds = new LinkedHashSet<>();
        // The newest events by time (idx_order_events_time_stamp), then their orders: a bounded read,
        // not an aggregate over the whole log. Twenty events per wanted order leaves room for orders
        // with several recent events.
        orderIds.addAll(jdbc.queryForList(
                "select order_id from (select order_id, time_stamp from order_events order by time_stamp desc limit ?) latest"
                        + " group by order_id order by max(time_stamp) desc limit ?",
                String.class, recent * 20, recent));
        orderIds.addAll(jdbc.queryForList(
                "select order_id from orders where id >= (select floor(random() * coalesce(max(id), 0)) from orders)"
                        + " order by id limit ?",
                String.class, random));
        for (String orderId : orderIds) {
            snapshot.executeWithoutResult(status -> check(orderId, inconsistent, gaps));
            sampled.increment();
        }
        return orderIds.size();
    }

    private void check(String orderId, Set<String> inconsistent, Set<String> gaps) {
        Optional<Order> row = orderRepository.findByOrderId(orderId);
        Optional<Order> latest = orderReplayService.replay(orderId);
        if (row.isPresent()) {
            ObjectNode differences = latest
                    .map(snapshot -> OrderChanges.diff(micros(LoadedOrders.toJson(snapshot)), micros(LoadedOrders.toJson(row.get()))))
                    .orElse(null);
            boolean notionalComparable = notionalComparable(row.get());
            if (differences != null && !notionalComparable) {
                differences.remove("notional");
            }
            if (differences == null) {
                inconsistent.add(orderId);
                log.warn("Event log inconsistent for order {}: the order has no events", orderId);
            } else if (!differences.isEmpty()) {
                inconsistent.add(orderId);
                log.warn("Event log inconsistent for order {}: the row differs from its latest event in {}",
                        orderId, differences);
            }
            if (notionalComparable) {
                checkNotional(row.get(), inconsistent);
            }
        }

        List<Long> versions = orderReplayService.history(orderId).stream().map(OrderEvent::getVersion).toList();
        if (!versions.isEmpty() && !orderReplayService.isContiguous(orderId)) {
            Set<Long> missing = new TreeSet<>();
            long highest = versions.stream().mapToLong(Long::longValue).max().orElse(0);
            for (long v = 1; v <= highest; v++) {
                if (!versions.contains(v)) {
                    missing.add(v);
                }
            }
            gaps.add(orderId);
            log.warn("Event log gap for order {}: missing versions {}", orderId, missing);
        }
    }

    /**
     * Whether the executions behind the order's notional are all still here. Retention archives order by
     * order, so a client order can outlive its market orders, whose executions leave with them.
     */
    private boolean notionalComparable(Order row) {
        return row.getLeg() != Leg.CLI || !Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from order_events e where e.order_id = ? and e.caused_by_order_id is not null"
                        + " and not exists (select 1 from orders o where o.order_id = e.caused_by_order_id))",
                Boolean.class, row.getOrderId()));
    }

    /** The running notional is the sum over the order's applied executions, a client order's over its tree's (SPEC-0143). */
    private void checkNotional(Order row, Set<String> inconsistent) {
        String orderId = row.getOrderId();
        BigDecimal summed = row.getLeg() == Leg.CLI
                ? executionRepository.sumNotionalByRootOrderId(orderId)
                : executionRepository.sumNotionalByOrderId(orderId);
        if (row.getNotional().compareTo(summed) == 0) {
            return;
        }
        inconsistent.add(orderId);
        log.warn("Event log inconsistent for order {}: running notional {} differs from the sum over its executions {}",
                orderId, plain(row.getNotional()), plain(summed));
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    /** The tree with every ISO instant rounded (half up) to the microsecond, as Postgres stores it. */
    static JsonNode micros(JsonNode node) {
        if (!(node instanceof ObjectNode object)) {
            return node;
        }
        ObjectNode copy = object.deepCopy();
        for (String name : new TreeSet<>(copy.propertyNames())) {
            JsonNode value = copy.get(name);
            if (value.isString() && value.asString().matches("\\d{4}-\\d{2}-\\d{2}T.*Z")) {
                try {
                    copy.put(name, Instant.parse(value.asString()).plusNanos(500).truncatedTo(ChronoUnit.MICROS).toString());
                } catch (java.time.format.DateTimeParseException e) {
                    // Not an instant after all: compare as it is.
                }
            }
        }
        return copy;
    }
}
