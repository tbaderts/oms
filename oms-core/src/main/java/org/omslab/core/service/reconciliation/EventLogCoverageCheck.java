package org.omslab.core.service.reconciliation;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks, for every order that got an event since the last run, that {@code orders.version} is the highest
 * version of its keys and that the keys run from 1 without a gap (SPEC-0147). One statement per time
 * slice over {@code order_event_keys} and {@code orders}: no event and no snapshot is read, and a command
 * that commits meanwhile is wholly in the statement's snapshot or not at all.
 *
 * <p>Which orders changed is read from {@code order_event_keys.recorded_at}, on the database's clock. An
 * {@code orders} row changed without an event is therefore not seen here; the sample of
 * {@link EventLogReconciler} is there for that.
 *
 * <p>How far it got is kept in memory. The first run, and the first one after {@link #reset}, looks back
 * {@code oms.reconciliation.coverage.lookback}. Later runs start {@code overlap} before the end of the
 * last one, because {@code recorded_at} is the start of a transaction that may commit after a run.
 */
@Component
public class EventLogCoverageCheck {

    /**
     * An order whose keys do not fit its row.
     *
     * @param orderVersion the version on the order row; null when there is no row, or more than one
     */
    public record Finding(String orderId, Long orderVersion, long highestVersion, long lowestVersion, long keys) {

        /** The row is not at the latest event, is missing, or is there twice. */
        public boolean inconsistent() {
            return orderVersion == null || orderVersion != highestVersion;
        }

        /** The versions are not 1 to n: with the primary key on (order, version), the count tells. */
        public boolean gap() {
            return keys != highestVersion || lowestVersion != 1;
        }
    }

    /**
     * What a run found.
     *
     * @param covered checks made; an order in two slices, or in the overlap, counts each time
     * @param findings one per order
     * @param failure why the run ended early, with what it found before that; null when it did not
     */
    public record Coverage(int covered, List<Finding> findings, RuntimeException failure) {}

    /**
     * The row's version is a subquery, not a join: until orders is first analysed, the planner takes it
     * for one row, whatever its size, and may join it by reading all of it for every order.
     * No constraint keeps order_id unique in orders, so two rows count as a finding instead of failing the run.
     */
    private static final String CHECK = """
            WITH changed AS (
              SELECT DISTINCT order_id FROM order_event_keys
              WHERE recorded_at >= ? AND recorded_at < ?
            ), checked AS (
              SELECT c.order_id,
                     (SELECT CASE count(*) WHEN 1 THEN max(version) END FROM orders WHERE order_id = c.order_id) AS order_version,
                     k.max_version, k.min_version, k.n
              FROM changed c
              CROSS JOIN LATERAL (
                SELECT max(order_version) AS max_version, min(order_version) AS min_version, count(*) AS n
                FROM order_event_keys WHERE order_id = c.order_id) k
            )
            SELECT count(*) AS covered,
                   coalesce(jsonb_agg(jsonb_build_object(
                       'orderId', order_id, 'orderVersion', order_version, 'highestVersion', max_version,
                       'lowestVersion', min_version, 'keys', n))
                     FILTER (WHERE order_version IS DISTINCT FROM max_version OR n <> max_version OR min_version <> 1),
                     '[]'::jsonb) AS findings
            FROM checked
            """;

    private final JdbcTemplate jdbc;
    private final Duration lookback;
    private final Duration overlap;
    private final Duration window;

    /** Every key recorded before this has been checked; null before the first run. */
    private OffsetDateTime checkedUntil;

    public EventLogCoverageCheck(
            JdbcTemplate jdbc,
            @Value("${oms.reconciliation.coverage.lookback:1h}") Duration lookback,
            @Value("${oms.reconciliation.coverage.overlap:2m}") Duration overlap,
            @Value("${oms.reconciliation.coverage.window:10m}") Duration window) {
        if (!window.isPositive()) {
            throw new IllegalArgumentException("oms.reconciliation.coverage.window must be positive, not " + window);
        }
        this.jdbc = jdbc;
        this.lookback = lookback;
        this.overlap = overlap;
        this.window = window;
    }

    /**
     * Checks everything recorded since the last run, in slices of at most {@code window}. When a slice
     * fails, the run ends there with the findings of the good ones, and the next goes on from there.
     */
    public synchronized Coverage run() {
        Map<String, Finding> found = new LinkedHashMap<>();
        int covered = 0;
        RuntimeException failure = null;
        try {
            OffsetDateTime now = jdbc.queryForObject("select now()", OffsetDateTime.class);
            OffsetDateTime from = checkedUntil == null ? now.minus(lookback) : checkedUntil.minus(overlap);
            while (from.isBefore(now)) {
                OffsetDateTime end = from.plus(window);
                OffsetDateTime until = end.isBefore(now) ? end : now;
                Coverage slice = check(from, until);
                covered += slice.covered();
                slice.findings().forEach(finding -> found.put(finding.orderId(), finding));
                if (checkedUntil == null || until.isAfter(checkedUntil)) {
                    checkedUntil = until;
                }
                from = until;
            }
        } catch (RuntimeException e) {
            failure = e;
        }
        return new Coverage(covered, List.copyOf(found.values()), failure);
    }

    /** Forgets how far it got, so that the next run looks back again. */
    public synchronized void reset() {
        checkedUntil = null;
    }

    private Coverage check(OffsetDateTime from, OffsetDateTime until) {
        return jdbc.queryForObject(CHECK,
                (row, n) -> new Coverage(row.getInt("covered"), findings(row.getString("findings")), null), from, until);
    }

    private static List<Finding> findings(String json) {
        Collection<Finding> findings = new ArrayList<>();
        for (JsonNode node : JsonMapper.shared().readTree(json)) {
            JsonNode orderVersion = node.get("orderVersion");
            findings.add(new Finding(node.get("orderId").asString(), orderVersion.isNull() ? null : orderVersion.asLong(),
                    node.get("highestVersion").asLong(), node.get("lowestVersion").asLong(), node.get("keys").asLong()));
        }
        return List.copyOf(findings);
    }
}
