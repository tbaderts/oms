---
type: Architecture
title: "Retention and Archive"
description: "How oms-core keeps its database to a retention window: order_events partitioned by month, closed orders archived after verifying a logical replica holds them, and emptied partitions dropped. The replica keeps the full history."
tags: [retention, archive, partitioning, replica, state-store, cqrs]
status: stable
updated: "2027-01-02T06:10:00Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-17T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/resources/db/changelog/017-partition-order-events.yaml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/RetentionJob.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ReplicaVerifier.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/PartitionMaintenance.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ReplicaSchema.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ArchivePreconditions.java"
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/RetentionJobIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PartitionMaintenanceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ReplicaIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ProjectionTableRemovalIntegrationTest.java"
relations:
  specifies: [/capabilities/retention-and-archive.md]
  decidedBy: [ADR-003]
---
# Retention and Archive

oms-core's database holds a **retention window**, not all history:
- every order that is open, or was closed within `oms.retention.closed-order-days` (default 30 days);
- the full history of every order lives on the **archive replica**, a PostgreSQL logical replica that
  does not replicate deletes.

An archived order is gone from the searches and the event log of oms-core. The read-only query service
(`oms-query`, port 8093) still serves it from the replica
([State Store](state-store.md#read-only-query-service)). Compliance retention (immutable storage,
regulatory periods) is out of scope.

## Partitioned event log

`order_events` is partitioned by range on `time_stamp`, one partition per month (UTC), named
`order_events_pYYYYMM`, plus `order_events_default` (changelog 017).
- **Keys.** PostgreSQL enforces uniqueness on a partitioned table only with the partition key, so
  `(order_id, version)` and `(order_id, command_id)` are enforced on **`order_event_keys`**.
  - Triggers keep it equal to the events' keys: an insert records the key, a delete forgets it, and
    a truncate empties the table.
  - The constraints keep their old names (`uq_order_events_order_id_version`,
    `uq_order_events_order_id_command_id`). A concurrent writer or a duplicate command fails exactly
    as before ([State Store](state-store.md), P-08).
- **The primary key** is `(id, time_stamp)`, because a partitioned table's key must include the
  partition key.
- **Legacy events** with no time stamp got `1970-01-01T00:00Z` as a marker for "unknown" when the
  table was migrated, and sit in the default partition.
- **Maintenance** (`PartitionMaintenance`, on the scheduler leader every hour):
  - keeps the current month and the next `oms.partitions.months-ahead` (2) created;
  - detaches and drops a monthly partition that ended before the retention period and that
    archiving has emptied;
  - never drops a partition that holds a row, nor the default partition;
  - detaches with `lock_timeout = 5s`: DETACH locks `order_events`, so behind a long transaction it
    gives up with a WARN, and the run stops dropping until the next one, so each detach holds appends
    back for at most 5 s.
  - Counter: `oms.retention.partitions_dropped`.
- **The migration copied the table.** On a large database it needs a maintenance window.

## The archive replica

- **Compose service** `postgres-replica` (port 5433, database `oms_replica`).
- **Publication.** The primary publishes `oms_history`: `orders`, `order_events`,
  `order_event_keys`, `executions` and `command_log`.
  - `publish = 'insert, update'`: **no deletes, no truncates**, so rows archived here stay there.
    Partition DDL is not replicated either.
  - `publish_via_partition_root`: `order_events` arrives as one table. The replica has monthly
    partitions only up to two months after its migration; the events of later months land in its
    default partition, because no maintenance runs there
    ([TD-32](../technical-debt/technical-debt-register.md#open-debt)).
  - The outbox is not published.
  - Also published are the columns `symbol`, `name` and `active` of `instrument`, for the query service
    ([Reference Data](../../domain/model/reference-data.md#the-instrument-sync)). A later changeset that
    writes `instrument` rows needs `context: primary`, or the row reaches the replica twice and
    replication stops.
  - Also published is `replication_heartbeat`: one row the primary updates every
    second, from which the query service reports replication lag. Archiving and verification ignore
    it.

### Start-up and keys of the replica

- **Start-up** (`ReplicaSchema`, when `oms.replica.enabled`):
  1. oms-core migrates the replica with the **same Liquibase changelog**, in context `replica`, so
     its schema is the primary's, without the publication. The primary runs context `primary`
     (`spring.liquibase.contexts`).
  2. It creates the subscription once, copying existing history (`copy_data`). When the
     subscription exists, it runs `REFRESH PUBLICATION`, so a table added to the
     publication later, such as the heartbeat, is subscribed and copied too.
  3. It drops tables that the primary no longer publishes ([below](#dropping-a-replicated-table)).
  - A replica that can't be reached is logged and does not stop oms-core; archiving then refuses.
- **Keys the replica must not enforce.** The replica keeps every row ever written, so a key that is
  unique only among the orders the OMS still holds can't hold there. Inserting a row it refuses
  would stop replication for every table, and with it archiving.
  - `uq_orders_session_cl_ord_id` is therefore dropped **on the replica only** (changelog
    `018-replica-relaxed-keys`). A precondition skips it on any database that publishes
    `oms_history`, so a Liquibase run without contexts can't apply it to the primary. Every other natural key there contains the order id. An order id
    is never used twice, also after archiving ([below](#archiving-closed-orders)).
  - **Rewrite rows in place, never delete and re-insert them.** An update replicates by row id; a
    delete does not replicate, so a re-inserted row arrives as a second copy. A row deleted only on the
    primary stays on the replica, and its order fails verification (`replica-mismatch`) until it is resolved by
    hand.
- **Read access.** oms-core reads the replica through a read-only pool (`ReplicaDatabase`). It
  connects as the replica database's owner, because it creates the subscription: read-only is a
  session default there, not a privilege boundary.
- **Settings and secrets.** The replica's credentials and the primary's conninfo
  (`REPLICA_DB_*`, `REPLICA_PRIMARY_CONNINFO`) come from the environment only.

## Archiving closed orders

`RetentionJob`, on the scheduler leader every `oms.retention.interval-ms` (10 minutes), takes up to
`oms.retention.batch-size` orders that are:
- `CLOSED`, with a CLOSE event older than the retention period;
- without a row in the outbox. A parked (dead-lettered) row counts too, so it keeps its order from
  being archived until it is redriven.

For each order:
1. **Verify.** For each history table, the order's row count and a checksum of its rows' content
   must be equal on the primary and the replica (`ReplicaVerifier`).
2. **Preconditions.** The rule is that post-trade analytics holds the order's history first. That
   capability ([Post-trade Analytics](../../capabilities/post-trade-analytics.md)) is only planned, so the check is pluggable (`AnalyticsHistoryCheck`) and **off**
   (`oms.retention.require-analytics=false`). Turning it on with an implementation needs no
   archiver change.
3. **Delete.** In one transaction, lock the order and re-check that it is still `CLOSED` at the
   version verified. Then write its id to `archived_order_ids` and delete its rows from every history
   table. The replica keeps them.

**Failures** keep every row and are retried on later runs. The job remembers them (in memory, up to
10,000 orders) and fills each batch with never-failed orders first, then the failed ones by fewest
failures, so orders that keep failing never take every place in the batch. Limits: beyond 10,000
remembered orders, new failures are not ordered last; and an order archived by another leader stays
remembered until the memory is lost on a restart or hand-over. An exception for one order fails that
order only (`error`). The reasons:
- a replica that differs or is behind (`replica-mismatch`);
- a replica that can't be reached (`replica-unreachable`);
- a refused precondition (`precondition`);
- a changed order (`changed`), which is not remembered as failed;
- an error (`error`).

Each is counted in `oms.retention.failures{reason}` and logged at WARN with the order id and the
reason. Other meters: `oms.retention.archived`, and the gauge `oms.retention.eligible`.

A create reusing an archived order's `(session_id, cl_ord_id)` is no longer refused as a duplicate:
that pair is unique among retained orders only. The replica then holds both orders.

**An archived order's id stays used.** A create that brings it is refused, because its first event would clash on
the replica and stop replication. oms-core finds the id in `archived_order_ids` on the primary, so the replica need
not be reachable. The table keeps one small row per archived order for good, is not replicated, and does not know
the orders that were archived before changelog 040. Rolling 040 back drops the table and forgets the ids.

### Known gap: orphaned log rows

A refused or failed command writes its `command_log` row in a transaction of its own, without
touching the order's version. The archiving transaction deletes the order's rows that are committed when
its delete statement starts. A row committed after that, for a command that ended at that moment, is not
deleted. It still reaches the replica, so nothing is lost, but it stays on the primary as an orphan.
So does the row of a refused or failed command that names an order the primary does not hold: an unknown one, or
one already archived, such as a late message from the venue
([TD-24](../technical-debt/technical-debt-register.md#open-debt)).

## Operating the archive replica

- **A replica that stays down** keeps WAL on the primary through its replication slot.
  `max_slot_wal_keep_size=2GB` caps it, then invalidates the slot. A replica that returns before that
  catches up by itself; after that, follow [the recovery](#recovering-from-an-invalidated-slot).
- **Schema changes.** Logical replication does not carry DDL.
  - oms-core migrates the primary first, then the replica, at start-up.
  - A changeset that adds a column to a published table can therefore stop replication briefly:
    from the first row with that column, until the replica is migrated.
  - Archiving fails safe meanwhile, because verification sees the replica behind.

### Dropping a replicated table

A change to a table that the replica lacks stops replication of **every** table. So the replica may drop a table
only after it has applied everything the primary wrote before dropping it. Changelog 038 is the example:

- **On the primary**, context `primary`: take the table out of the publication, then drop it. If someone reads the
  table for more than 5 s, the start fails; the next one goes on from there.
- **On the replica**, context `replica_drained`: `ReplicaSchema` runs these changesets only once the replica has
  caught up. It writes a heartbeat on the primary and waits up to 10 s for it to arrive. A new replica has
  nothing to wait for and runs them at once.
- **When the replica is behind**, or someone reads the table there for more than 5 s, a WARN says that the table
  stays. It does no harm, and the next start of oms-core tries again.
- **All instances stop for the upgrade.** An old one would still write to the dropped table.
- **To roll back**, stop every instance and let the replica catch up. Roll back the replica first, with the contexts
  `replica,replica_drained`, then the primary. The other way round, the primary publishes a table that the replica
  does not have. The tables come back empty, also on a replica that had kept its rows: the primary counts the ids from
  1 again, and an old row would clash with a new one and stop replication. A replica that missed the upgrade
  altogether has nothing to roll back: **check that its `order_execution_projection` is empty before you roll back
  the primary**, and `TRUNCATE` that table if not.

### Recovering from an invalidated slot

`pg_replication_slots` on the primary shows the slot with `wal_status = 'lost'`. Then:
1. stop every oms-core instance, so that nothing is archived meanwhile, and `oms-query`, which would
   serve incomplete data; back up the replica;
2. on the replica, `DROP SUBSCRIPTION oms_history` (or the configured name), outside a transaction. It
   also drops the slot of the same name on the primary, so the primary must be reachable. If the slot
   is still in `pg_replication_slots` there, remove it with `pg_drop_replication_slot`: step 4 cannot
   subscribe while it exists;
3. in every published table of the replica, `replication_heartbeat` included, delete the rows whose
   primary key the primary still holds. The new copy brings them again, and would fail on them;
4. start oms-core, which subscribes again with a full copy of what the primary holds. A failure is only a
   WARN, `[replica] not ready, archiving will refuse until it is`, and oms-core runs on without a replica;
5. start `oms-query` once every row of `pg_subscription_rel` on the replica has `srsubstate = 'r'`. The log
   line `[replica] subscription … active` does not mean that the copy is complete.

**Never truncate the replica's history tables or re-create its database** once an order has been archived: the
replica holds the only copy of archived orders. Only a stack whose archive may be lost, such as a
local one, can start again with an empty replica. The steps are derived from the code: nobody has run
them and no test covers them, so try them on a copy first.

Related: [Retention and Archive (capability)](../../capabilities/retention-and-archive.md), [State Store](state-store.md), [Order Event](../../domain/model/order-event.md),
[Local Docker Stack](../../infrastructure/local-docker-stack.md),
[Order Expiry and Close](../../capabilities/order-expiry-and-close.md).
