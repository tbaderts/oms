package org.omslab.core.archive;

import java.time.Clock;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.omslab.core.service.command.UsedOrderIds;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.leadership.Role;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * Archives closed orders past the retention period (SPEC-0052).
 *
 * <p>Every {@code oms.retention.interval-ms} (default 10 minutes), on the scheduler leader only
 * (SPEC-0048), it takes up to {@code oms.retention.batch-size} orders that are CLOSED, whose CLOSE
 * event is older than {@code oms.retention.closed-order-days}, and that have no pending outbox row.
 * For each:
 * <ol>
 *   <li>the archive replica must hold its complete history, row for row ({@link ReplicaVerifier});</li>
 *   <li>the {@link ArchivePreconditions} must not refuse it;</li>
 *   <li>then, in one transaction that locks the order and re-checks it is still CLOSED at the version
 *       verified, its id is kept as used ({@link UsedOrderIds}, SPEC-0204) and its rows are deleted
 *       from every history table. The replica does not replicate deletes, so it keeps them.</li>
 * </ol>
 * A failed order keeps every row, is counted in {@code oms.retention.failures} with its reason, logged
 * at WARN with its id, and retried on a later run, after the orders that never failed, so failing
 * orders cannot starve the batch. Without a replica nothing is archived.
 */
@Component
@Slf4j
public class RetentionJob {

    /** What happened to one order. */
    public enum Outcome { ARCHIVED, REPLICA_MISMATCH, REPLICA_UNREACHABLE, PRECONDITION, CHANGED, ERROR }

    /** The tables an archived order's rows are deleted from, most dependent first. */
    private static final List<String> DELETE_ORDER =
            List.of("command_log", "executions", "order_event_keys", "order_events", "orders");

    private final JdbcTemplate jdbc;
    private final UsedOrderIds usedOrderIds;
    private final TransactionTemplate tx;
    private final Leadership leadership;
    private final Optional<ReplicaVerifier> verifier;
    private final ArchivePreconditions preconditions;
    private final MeterRegistry meters;
    private final Clock clock;
    private final boolean enabled;
    private final int retentionDays;
    private final int batchSize;
    private final Counter archived;
    private final AtomicInteger eligible = new AtomicInteger();

    /** Most failed orders remembered; beyond it new failures are not ordered last, only retried. */
    static final int MAX_REMEMBERED_FAILURES = 10_000;

    /**
     * Failures per order not yet archived, so a run takes never-failed orders first: orders that keep
     * failing must not take every place in the batch, run after run. In memory: a new leader starts
     * afresh, which only costs one batch of retries.
     */
    private final Map<String, Integer> failures = new HashMap<>();
    private boolean reportedNoReplica;

    @Autowired
    public RetentionJob(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            Leadership leadership,
            Optional<ReplicaDatabase> replica,
            ArchivePreconditions preconditions,
            MeterRegistry meters,
            Clock clock,
            @Value("${oms.retention.enabled:true}") boolean enabled,
            @Value("${oms.retention.closed-order-days:30}") int retentionDays,
            @Value("${oms.retention.batch-size:200}") int batchSize) {
        this(jdbc, transactionManager, leadership, replica.map(r -> new ReplicaVerifier(jdbc, r.jdbc())),
                preconditions, meters, clock, enabled, retentionDays, batchSize, true);
    }

    /** With an explicit verifier: tests use it to point at an unreachable replica. */
    public RetentionJob(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            Leadership leadership,
            Optional<ReplicaVerifier> verifier,
            ArchivePreconditions preconditions,
            MeterRegistry meters,
            Clock clock,
            boolean enabled,
            int retentionDays,
            int batchSize,
            boolean registerGauge) {
        this.jdbc = jdbc;
        this.usedOrderIds = new UsedOrderIds(jdbc);
        this.tx = new TransactionTemplate(transactionManager);
        this.leadership = leadership;
        this.verifier = verifier;
        this.preconditions = preconditions;
        this.meters = meters;
        this.clock = clock;
        this.enabled = enabled;
        this.retentionDays = retentionDays;
        this.batchSize = batchSize;
        this.archived = Counter.builder("oms.retention.archived")
                .description("Closed orders archived: verified on the replica, then deleted here")
                .register(meters);
        if (registerGauge) {
            meters.gauge("oms.retention.eligible", eligible);
        }
    }

    @Scheduled(
            fixedDelayString = "${oms.retention.interval-ms:600000}",
            initialDelayString = "${oms.retention.initial-delay-ms:120000}")
    void scheduled() {
        if (!enabled || !leadership.holds(Role.SCHEDULER)) {
            return;
        }
        if (verifier.isEmpty()) {
            if (!reportedNoReplica) {
                log.info("[retention] archiving is off: no archive replica (oms.replica.enabled=false)");
                reportedNoReplica = true;
            }
            return;
        }
        try {
            run();
        } catch (RuntimeException e) {
            log.error("Retention run failed: {}", e.toString(), e);
        }
    }

    /** One run: the outcome per eligible order, in the order they were taken. */
    public Map<String, Outcome> run() {
        Map<String, Outcome> outcomes = new LinkedHashMap<>();
        if (verifier.isEmpty()) {
            return outcomes;
        }
        Instant cutoff = clock.instant().minusSeconds(86_400L * retentionDays);
        // Enough candidates that, however many of them failed before, a batch of never-failed ones fits.
        List<String> candidates = jdbc.queryForList(
                "select o.order_id from orders o"
                        + " where o.state = 'CLOSED'"
                        + " and exists (select 1 from order_events e where e.order_id = o.order_id and e.event = 'CLOSE' and e.time_stamp < ?)"
                        + " and not exists (select 1 from outbox x where x.order_id = o.order_id)"
                        + " order by o.id limit ?",
                String.class, Timestamp.from(cutoff), batchSize + failures.size());
        // Never-failed first, then by fewest failures; the sort is stable, so oldest first within each.
        List<String> orderIds = candidates.stream()
                .sorted(Comparator.comparingInt(id -> failures.getOrDefault(id, 0)))
                .limit(batchSize)
                .toList();
        eligible.set(orderIds.size());
        for (String orderId : orderIds) {
            Outcome outcome;
            try {
                outcome = archive(orderId);
            } catch (RuntimeException e) {
                // anything archive() does not map itself (the primary-side checksum query, a
                // precondition that throws): this order fails, the run goes on
                outcome = fail(orderId, Outcome.ERROR, "error: " + e);
            }
            outcomes.put(orderId, outcome);
            if (outcome == Outcome.ARCHIVED || outcome == Outcome.CHANGED) {
                failures.remove(orderId);
            } else if (failures.containsKey(orderId) || failures.size() < MAX_REMEMBERED_FAILURES) {
                failures.merge(orderId, 1, Integer::sum);
            }
        }
        return outcomes;
    }

    private Outcome archive(String orderId) {
        Long version;
        try {
            version = jdbc.queryForObject("select version from orders where order_id = ?", Long.class, orderId);
        } catch (EmptyResultDataAccessException e) {
            // archived meanwhile, e.g. by the previous leader just before a hand-over
            return fail(orderId, Outcome.CHANGED, "changed: the order is gone");
        }
        try {
            ReplicaVerifier.Result result = verifier.orElseThrow().verify(orderId);
            if (result instanceof ReplicaVerifier.Mismatch m) {
                return fail(orderId, Outcome.REPLICA_MISMATCH,
                        "replica-mismatch on " + m.table() + " (primary " + m.primary() + ", replica " + m.replica() + ")");
            }
        } catch (ReplicaVerifier.ReplicaUnreachableException e) {
            return fail(orderId, Outcome.REPLICA_UNREACHABLE, "replica-unreachable: " + e.getMessage());
        }
        Optional<String> refused = preconditions.refuse(orderId);
        if (refused.isPresent()) {
            return fail(orderId, Outcome.PRECONDITION, "precondition: " + refused.get());
        }
        try {
            Boolean deleted = tx.execute(s -> {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "select state, version from orders where order_id = ? for update", orderId);
                if (rows.isEmpty()) {
                    return false; // gone since it was verified: changed, not an error
                }
                Map<String, Object> locked = rows.get(0);
                if (!"CLOSED".equals(locked.get("state")) || !version.equals(((Number) locked.get("version")).longValue())) {
                    return false;
                }
                usedOrderIds.recordArchived(orderId);
                for (String table : DELETE_ORDER) {
                    jdbc.update("delete from " + table + " where order_id = ?", orderId);
                }
                return true;
            });
            if (!Boolean.TRUE.equals(deleted)) {
                return fail(orderId, Outcome.CHANGED, "changed: the order is no longer CLOSED at the version verified");
            }
        } catch (RuntimeException e) {
            return fail(orderId, Outcome.ERROR, "error: " + e);
        }
        archived.increment();
        log.info("[retention] archived order {} (version {})", orderId, version);
        return Outcome.ARCHIVED;
    }

    private Outcome fail(String orderId, Outcome outcome, String reason) {
        meters.counter("oms.retention.failures", "reason", outcome.name().toLowerCase().replace('_', '-')).increment();
        log.warn("[retention] order {} not archived: {}", orderId, reason);
        return outcome;
    }
}
