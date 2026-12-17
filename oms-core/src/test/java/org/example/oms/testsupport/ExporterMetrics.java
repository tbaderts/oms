package org.example.oms.testsupport;

import java.util.Set;

/**
 * Metric names that come from the Kafka exporter (kafka-exporter container) and Alloy's built-in
 * Postgres exporter, not from a Micrometer
 * meter (SPEC-0133), so neither {@link KnownMeters} nor {@link SourceMeters} knows them. Pinned
 * here as confirmed in Mimir on 2026-12-16 (design.md, Decisions); that they still exist is
 * checked live by {@code dashboard-panel-check.ps1} and {@code infrastructure-monitoring-check.ps1}.
 */
public final class ExporterMetrics {

    public static final Set<String> NAMES = Set.of(
            "up",
            "pg_up",
            "pg_stat_database_numbackends",
            "pg_stat_database_xact_commit",
            "pg_stat_database_xact_rollback",
            "pg_stat_database_deadlocks",
            "pg_stat_database_blks_hit",
            "pg_stat_database_blks_read",
            "pg_database_size_bytes",
            "pg_replication_slot_slot_current_wal_lsn",
            "pg_replication_slot_slot_confirmed_flush_lsn",
            "pg_replication_slot_slot_is_active",
            "kafka_brokers",
            "kafka_consumergroup_lag",
            "kafka_consumergroup_members",
            "kafka_topic_partitions",
            "kafka_topic_partition_current_offset");

    private ExporterMetrics() {
    }
}
