---
type: system
title: Persistence, Partitioning and Archiving
description: oms-core's PostgreSQL storage. Covers the Liquibase-managed tables and entities, pooled sequences, row locks and the event-version optimistic lock, the monthly order_events partitions, the logical archive replica, closed-order retention, and the advisory-lock leadership that keeps singleton jobs on one instance.
tags: [oms-core, postgresql, liquibase, jpa, partitioning, replication, retention, leadership]
sources:
  - id: openwiki-source-4157c336a599e91881431178
    resource: repo://oms-core/src/main/java/org/omslab/common/model/Order.java
  - id: openwiki-source-6fe60507390c29ae21ff4336
    resource: repo://oms-core/src/main/java/org/omslab/core/archive/PartitionMaintenance.java
  - id: openwiki-source-603d151269abad2d3117a187
    resource: repo://oms-core/src/main/java/org/omslab/core/archive/ReplicaSchema.java
  - id: openwiki-source-6c62bc0057c2fd7d647e8e52
    resource: repo://oms-core/src/main/java/org/omslab/core/archive/ReplicationHeartbeat.java
  - id: openwiki-source-b2f6d20a55efaf58ace33726
    resource: repo://oms-core/src/main/java/org/omslab/core/archive/ReplicaVerifier.java
  - id: openwiki-source-7acef126ae03bb591c130620
    resource: repo://oms-core/src/main/java/org/omslab/core/archive/RetentionJob.java
  - id: openwiki-source-9a1c8f5ae6462340180111e9
    resource: repo://oms-core/src/main/java/org/omslab/core/health/ReplicationHealthIndicator.java
  - id: openwiki-source-7d67d13ecf8c9b2b0bf826fd
    resource: repo://oms-core/src/main/java/org/omslab/core/health/ReplicationLagMetrics.java
  - id: openwiki-source-b348d91d4f816ec0fea870d3
    resource: repo://oms-core/src/main/java/org/omslab/core/repository/OrderRepository.java
  - id: openwiki-source-86cfd1b3456c050a3290e300
    resource: repo://oms-core/src/main/java/org/omslab/core/service/leadership/Leadership.java
  - id: openwiki-source-f406abb79ef17979767dda6a
    resource: repo://oms-core/src/main/java/org/omslab/core/service/leadership/LeadershipHealthIndicator.java
  - id: openwiki-source-0f38325bc1d5e6e1cc55e021
    resource: repo://oms-core/src/main/java/org/omslab/core/service/leadership/LeadershipMetrics.java
  - id: openwiki-source-72f69bb7f35c67b8ded1d575
    resource: repo://oms-core/src/main/java/org/omslab/core/service/leadership/Role.java
  - id: openwiki-source-68bac3d0aa89ffc2500e4774
    resource: repo://oms-core/src/main/resources/application-query.yml
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-d5e7982e5e24c282087b5180
    resource: repo://oms-core/src/main/resources/db/changelog/015-pointer-outbox-and-pooled-sequences.yaml
  - id: openwiki-source-799b95ba236766659fcedc54
    resource: repo://oms-core/src/main/resources/db/changelog/017-partition-order-events.yaml
  - id: openwiki-source-683642a74c612bbdbf86a427
    resource: repo://oms-core/src/main/resources/db/changelog/018-replica-relaxed-keys.yaml
  - id: openwiki-source-39e97b2b6913b9a855eb7d17
    resource: repo://oms-core/src/main/resources/db/changelog/022-replication-heartbeat.yaml
  - id: openwiki-source-ce704ace130973b537889203
    resource: repo://oms-core/src/main/resources/db/changelog/027-reference-data.yaml
  - id: openwiki-source-c06033dc160d15eac5428745
    resource: repo://oms-core/src/main/resources/db/changelog/031-order-notional.yaml
  - id: openwiki-source-ee1eface3e7b408503a2007d
    resource: repo://oms-core/src/main/resources/db/changelog/036-instrument-sync.yaml
  - id: openwiki-source-80b381c4325f3e0bfdfa3866
    resource: repo://oms-core/src/main/resources/db/changelog/db.changelog-master.yaml
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
---

# Persistence, Partitioning and Archiving

oms-core keeps all of its state in one PostgreSQL database. Liquibase owns the schema:

- `oms-core/src/main/resources/db/changelog/`, starting from `db.changelog-master.yaml`.
- Hibernate runs with `ddl-auto: validate`, so oms-core refuses to start against a schema that does
  not match its entities.
- To change the schema, add a new numbered changelog file and include it from the master. Never edit
  an applied changeset.

<!-- openwiki: mermaid parse failed and this diagram was converted to a text fence so it does not break rendering. Fix the diagram source and restore the mermaid fence. Parser error: Heuristic: a semicolon inside a label breaks rendering; rephrase the label. -->
```text
flowchart LR
  core["oms-core (default profile)"]:::container
  ret["RetentionJob (SCHEDULER leader)"]
  hb["ReplicationHeartbeat (every instance, 1 s)"]
  pri[("postgres primary orders, order_events, executions, command_log, projection, replication_heartbeat")]:::ext
  pub(["publication oms_history insert, update; +instrument (selected columns)"])
  rep[("postgres-replica keeps every order")]:::ext
  q["oms-query (profile query, port 8093)"]:::container
  clients["oms-ui / API clients"]:::ext

  core --"JDBC: one tx per command" --> pri
  hb --"JDBC: UPDATE beat_at" --> pri
  pri --> pub
  pub --"logical replication subscription oms_history" --> rep
  ret --"JDBC: verify history" --> rep
  ret --"JDBC: DELETE closed orders" --> pri
  q --"JDBC read-only session" --> rep
  clients --"REST /api/query/**" --> q

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
```

Deletes are not published, so what `RetentionJob` removes from the primary stays on the replica, and
`oms-query` can still serve it. The heartbeat row travels the same replication stream as the orders,
so its age on the replica is the lag `oms-query` reports.

## Tables

| Table | Entity | Purpose |
|---|---|---|
| `orders` | `org.omslab.common.model.Order` | Current order state. `txNr` = version of the latest event |
| `executions` | `org.omslab.common.model.Execution` | Venue fills, unique on `(order_id, exec_id)`. Each carries the order's resulting `cumQty`/`leavesQty`/`avgPx`, its `status` (APPLIED, busted…), the applying event version and its Kafka key |
| `order_events` | `oms.model.OrderEvent` | Append-only event log, partitioned monthly. See [Event Log, Versioning and Replay](event-log-and-versioning.md) |
| `order_event_keys` | — (trigger-maintained) | The event log's unique keys `(order_id, version)` and `(order_id, command_id)` |
| `outbox` | `oms.model.OutboxMessage` | Rows staged for Kafka. See [Transactional Outbox](outbox-and-kafka-publishing.md) |
| `command_log` | `oms.model.CommandLogEntry` | Every command attempt and its outcome. See [Command Intake and Dispatch](command-processing.md) |
| `order_execution_projection` | `oms.model.OrderExecutionProjectionRow` | Read model of fills joined with their order. See [Query API, Metamodel and Projections](query-api-and-projections.md) |
| `held_command_keys` | — | Order trees held behind a dead-lettered command (changelog 035, SPEC-0149). See [Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md) |
| `instrument`, `account`, `account_limit` | — | Reference data and per-account pre-trade limits (changelogs 027 to 029, SPEC-0103). See [Validation, Limits and Calendar](validation-limits-and-calendar.md) |
| `replication_heartbeat` | — (`ReplicationHeartbeat`, plain JDBC) | One row whose `beat_at` the primary sets every second; replicated so the query service can measure lag (changelog 022, SPEC-0021) |

Order trees (SPEC-0022, SPEC-0023) added `leg`, `place_qty`, `avg_px`, `pending_order_qty` and
`pending_price` to `orders`, and `root_order_id`, `caused_by_order_id` and `caused_by_version` to
`order_events` (changelogs 023 and 024).

Every quantity and price column is `decimal(18,8)` (changelog 008, SPEC-0039). `orders.notional`, the
running sum behind `avgPx`, is `NUMERIC(38,16)`, so that a product of two such values is exact
(changelog 031, SPEC-0143). `orders.notices` holds the order's notices as JSON (changelog 026,
SPEC-0094).

### Concurrency on the order row

- **Optimistic.** `Order.txNr` has no Hibernate `@Version`. The optimistic lock is the event log
  instead: two writers that read the same version both try to append `txNr + 1`, and the unique
  `(order_id, version)` key lets only one of them commit. That is why every write of an order must
  append an event.
- **Pessimistic.** Every pipeline that changes an order locks it through `TreeLock`: the tree's root
  row first, then the order's, each with `OrderRepository.findLockedByOrderId` (`PESSIMISTIC_WRITE`,
  i.e. `SELECT … FOR UPDATE`). Concurrent commands on one tree then queue behind each other instead
  of losing the version race, and the fixed lock order rules out deadlocks. A queued redelivery sees
  the first copy's committed event and is refused as a duplicate. See [Order Trees](order-trees.md).

### Limits on every wait

No pooled session waits without a bound (SPEC-0136). The connection options set the limits, and
`DatabaseTimeoutGuard` checks them at start-up:

| Limit | Default | When it runs out |
|---|---|---|
| `lock_timeout` (`DB_LOCK_TIMEOUT_MS`) | 3 s | A Kafka command is retried as a concurrency failure; REST answers a retryable 409 |
| `statement_timeout` (`DB_STATEMENT_TIMEOUT_MS`) | 30 s | The statement fails |
| `idle_in_transaction_session_timeout` (`DB_IDLE_IN_TRANSACTION_TIMEOUT_MS`) | 60 s | PostgreSQL ends the session and releases its locks |
| Connection from the pool (`DB_CONNECTION_TIMEOUT_MS`) | 5 s | The caller gets an error instead of waiting |

The idle limit must stay above the outbox relay's drain timeout, because the relay awaits the broker
inside its transaction. Liquibase migrates on a connection of its own that keeps only the lock limit.

### Ids

`order_seq` and `execution_seq` hand out ids in blocks of 50 (changelog 015, SPEC-0047). Hibernate
uses the `pooled-lo` optimizer and JDBC batching (`batch_size: 50`, ordered inserts and updates). A
fill therefore does not pay one sequence round trip per row. Pooled ids can be out of commit order
across instances, which is why the outbox claim enforces per-order **version** order, not id order.

## Monthly partitions of `order_events`

Changelog 017 (SPEC-0052) turns `order_events` into a table **partitioned by month on
`time_stamp`** (UTC), with a default partition. Uniqueness moves to `order_event_keys`, because
PostgreSQL only enforces uniqueness on a partitioned table when the key includes the partition key.

`PartitionMaintenance` runs every `oms.partitions.interval-ms` (1 h), **on the scheduler leader
only**:

- **Ahead.** It keeps the current month and the next `oms.partitions.months-ahead` (2) partitions in
  place. Once rows for a month have landed in the default partition, that month's partition can no
  longer be created, so a failure here is logged at ERROR.
- **Behind.** It detaches and drops a monthly partition that ended before both the retention period
  and the current month, **and** that archiving has emptied. A partition still holding a retained
  order's event stays. The default partition is never dropped.

Disable it with `oms.partitions.enabled=false`.

## The archive replica

The archive replica (SPEC-0052) is a second PostgreSQL instance (`postgres-replica`, host port 5433)
that keeps **every order ever written**. It is off by default (`oms.replica.enabled`). The root
docker-compose turns it on.

- **Schema.** At startup `ReplicaSchema` migrates the replica with the **same changelog** in Liquibase
  context `replica`. The primary runs context `primary`, so primary-only changesets such as the
  publication are skipped there. DDL is not replicated.
- **Replication.** The primary publishes `oms_history` for `orders`, `order_events`,
  `order_event_keys`, `executions`, `command_log`, `order_execution_projection`, `instrument`
  (only the `symbol`, `name`, `active` columns) and `replication_heartbeat`, all with
  `publish = 'insert, update'`. **Deletes are not replicated**, so the replica keeps what the
  primary archives. `ReplicaSchema` subscribes the replica once, using
  `oms.replica.primary-conninfo`. On later starts it runs `ALTER SUBSCRIPTION … REFRESH PUBLICATION`,
  because a subscription never picks up tables added to the publication by itself (such as
  `replication_heartbeat` or `instrument`).
- **Instrument copy.** The changelog seeds `instrument` on both databases, so when the subscription
  is about to copy the table — at creation, when it is first published, or after a rollback that took
  it out of the publication — `ReplicaSchema` empties the replica's `instrument` rows first, so the
  copy's primary key does not collide with rows already there. A table that has been copied is never
  copied again, so it stays. It never empties a database that itself publishes `oms_history` (a
  primary, whatever the URL says). An advisory lock serializes this across starting instances, so a
  second one does not empty the table after the first has filled it.
- **Relaxed keys.** Changelog 018 drops the `(session_id, cl_ord_id)` uniqueness on the replica only.
  After archiving, a client may reuse a clOrdId on the primary, and the replica must accept that row.
  Every other natural key includes the order id, which is never reused.
- **Connection.** `ReplicaDatabase` is a read-only connection that is deliberately **not** a
  `DataSource` bean, because a second one would make Spring Boot's auto-configuration back off from
  the primary.
- **Unreachable replica.** It is logged and oms-core still starts, but archiving then refuses,
  because it cannot verify anything.

## Replication heartbeat and lag (SPEC-0021)

The read-only query service on the replica must know how stale it is. `ReplicationHeartbeat` runs on
every primary instance with the replica on (no leadership needed: several instances updating one row
is harmless). It sets `replication_heartbeat.beat_at` to the database clock every second, and waits
until `ReplicaSchema` has migrated and subscribed the replica in this run, so it never changes a
table the replica lacks. Failures count in `oms.replica.heartbeat.failures`.

On `oms-query`, `ReplicationHealthIndicator` (health component `replication`, group
`/actuator/health/replica`) reads `clock_timestamp() - beat_at` and `pg_stat_subscription`:

| Situation | Health |
|---|---|
| No subscription named `oms.query.subscription` | DOWN `no-subscription`: this database is not the replica |
| No heartbeat yet | DOWN `no-heartbeat` |
| Heartbeat within `oms.query.max-replication-lag` (30 s) | UP |
| Heartbeat older, but the apply worker runs, is caught up and heard from the primary within `oms.query.stream-silence-limit` (2 min) | UP `primary-idle`: only the primary's oms-core is down |
| Otherwise | DOWN `lag-exceeded` |

`oms.query.replication.lag` (ms) exposes the same figure as a gauge. Lag is measured with the
replica's clock against the primary's, so clock skew between hosts shifts it.

## Retention

`RetentionJob` runs every `oms.retention.interval-ms` (10 min), on the scheduler leader only. It
takes up to `oms.retention.batch-size` (200) orders that are CLOSED, whose CLOSE event is older than
`oms.retention.closed-order-days` (30), and that have no pending outbox row. For each one:

1. `ReplicaVerifier` checks that the replica holds the order's complete history. For each history
   table it compares the row count and a content checksum computed identically on both databases.
   Both run the same changelog, so each row's JSON text matches.
2. `ArchivePreconditions` must not refuse it. Optionally (`oms.retention.require-analytics`, off),
   it also requires post-trade analytics to hold the history via `AnalyticsHistoryCheck`. Nothing
   implements that check yet.
3. In one transaction it locks the order, re-checks that the order is still CLOSED at the verified
   version, and deletes the order's rows from every history table on the **primary**.

A failing order keeps all its rows. It is counted in `oms.retention.failures`, logged at WARN, and
retried after orders that never failed, so it cannot starve the batch. **Without a replica nothing
is archived.**

## Leadership: one instance per singleton job

Several oms-core instances can share one database. `Leadership` gives each **`Role`** to exactly one
of them using a **session-level PostgreSQL advisory lock**:

| Role | Lock key | Guards |
|---|---|---|
| `OUTBOX_RELAY` | `0x4F4D5301` | Draining the outbox, which keeps per-aggregate order |
| `SCHEDULER` | `0x4F4D5302` | End of day and order expiry, event-log reconciler, partition maintenance, retention, the gauge of orders by state |

How it works:

- Each lock is held on a dedicated JDBC connection opened outside the Hikari pool. The pool keeps its
  size, and the connection is never recycled behind the lock's back. TCP keepalive and a socket
  timeout make a dead leader's session detectable.
- `holds(role)` answers from what this instance holds, after checking the session is still alive.
  If it does not hold the role, it tries to take the lock. An instance therefore never acts on a lock
  it has lost.
- `heldAtLastCheck(role)` answers from the last check without a lock or I/O. Only gauges use it
  (SPEC-0139).
- If the leader stops or its session dies, PostgreSQL releases the lock and another instance takes
  the role on its next attempt.
- On graceful shutdown the roles are released after the relay has stopped. See the relay's lifecycle
  in [Transactional Outbox](outbox-and-kafka-publishing.md).

`/actuator/health/leadership` shows which roles this instance holds (`LeadershipHealthIndicator`,
always UP: a follower is healthy). The `oms.leadership.held{role}` gauge (`LeadershipMetrics`) is 1
while this instance holds a role and 0 otherwise; summed over instances it should be exactly 1 per
role.

## Configuration summary

| Property | Default | Effect |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | localhost:5432/postgres | Primary database. The URL may not set `options`: the time limits above use it |
| `REPLICA_ENABLED` | false | Archive replica and retention |
| `REPLICA_DB_URL` / `_USER` / `_PASSWORD` / `REPLICA_PRIMARY_CONNINFO` / `REPLICA_SUBSCRIPTION` | — | Replica connection and subscription |
| `OMS_QUERY_MAX_REPLICATION_LAG`, `OMS_QUERY_STREAM_SILENCE_LIMIT` | PT30S, PT2M | Query service health thresholds |
| `OMS_PARTITIONS_ENABLED`, `OMS_PARTITIONS_MONTHS_AHEAD` | true, 2 | Partition maintenance |
| `OMS_RETENTION_ENABLED`, `OMS_RETENTION_CLOSED_ORDER_DAYS` | true, 30 | Retention, which also needs the replica |

## Tests

In `oms-core/src/test/java/org/omslab/core/integration`:

- Migrations: `LiquibaseMigrationIntegrationTest` and the `*MigrationIntegrationTest` classes.
- Partitions: `PartitionMigrationIntegrationTest`, `PartitionMaintenanceIntegrationTest`,
  `PartitionUniquenessIntegrationTest`.
- Replica and retention: `ReplicaIntegrationTest`, `RetentionJobIntegrationTest`,
  `RetentionLeadershipIntegrationTest`.
- Ids and versions: `PooledSequenceIntegrationTest`, `TwoInstanceIntegrationTest`,
  `OrderVersionTwoInstanceIntegrationTest`.

`AbstractArchiveIntegrationTest` starts the primary and replica containers.
