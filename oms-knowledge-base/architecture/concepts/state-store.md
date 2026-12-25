---
aliases: [oms-framework/oms-state-store]
type: Architecture
title: "State Store"
description: "How oms-core stores order state: the orders and executions tables, the append-only order_events log with snapshots, the command log, the transactional outbox and the projections, all written in one transaction."
tags: [state-store, event-sourcing, persistence, outbox, cqrs]
status: draft
updated: "2026-12-25T13:30:00Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OrderReplayService.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/projection/Projection.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/db.changelog-master.yaml"
  - resource: "repo:oms-core/src/test/java/org/example/oms/service/OrderEventAppenderTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/service/OrderReplayServiceTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/model/OrderEventSchemaVersion.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/replay/StoredEventDecoder.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/eventlog/OrderSnapshotCodec.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/eventlog/SnapshotUpcasters.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/eventlog/TxNrIsEventVersionStep.java"
  - resource: "repo:oms-core/src/main/resources/application-query.yml"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/QueryProfileGuard.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/health/ReplicationHealthIndicator.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/archive/ReplicationHeartbeat.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/QueryServiceReplicaIntegrationTest.java"
---
# State Store

oms-core keeps its state in one PostgreSQL database, managed by Liquibase (`ddl-auto: validate`).
Every command that changes an order writes **all** of the following in **one** transaction, so they
can never disagree:

| Store | Table | What it holds | Detail |
|---|---|---|---|
| Current state | `orders` | The order as it is now, versioned with `txNr`, the version of its latest event: its optimistic lock, and the transaction sequence published as `eventId` / `orderVersion` (SPEC-0088). Its `notices` column (`jsonb`, changelog 026, SPEC-0094) holds what the OMS recorded about the order | [Order](../../domain/model/order.md) |
| Fills | `executions` | One row per fill, unique on `(orderId, execId)`, with the order's `avgPx` and version as of that fill | [Execution](../../domain/model/execution.md) |
| Event log | `order_events` | One row per change: per-order `version`, the command, resulting state, a full order snapshot, metadata and a field diff | [Order Event](../../domain/model/order-event.md) |
| Command log | `command_log` | Every command received and its outcome (applied, refused, forbidden, failed), with the payload of those not applied; every operator redrive | [Command Log](../../domain/model/command-log.md) |
| Outbox | `outbox` | What must be published to Kafka, drained after commit | [Outbox Message](../../domain/model/outbox-message.md) |
| Projections | e.g. `order_execution_projection` | Read models computed from the change, rebuildable from the log | [Projections](projections.md) |

## How a change is written

1. A command processor loads the order (row-locked for lifecycle commands) and runs its task
   pipeline ([Task Orchestrator](../../framework/task-orchestrator.md),
   [State Machine](../../framework/state-machine.md)).
2. `OrderEventAppender` is the only writer of `order_events`. It takes the next version from the
   order (`txNr + 1`), writes the event with the snapshot, and stages the outbox rows and projection
   rows in the caller's transaction.
3. The transaction commits. A unique-constraint violation on `(order_id, version)` means another
   writer won the race; the command is retried or refused, never applied twice.
4. `OutboxRelay` publishes the staged messages to Kafka after commit, in commit order per order
   ([ADR-005](../decisions/ADR-005-transactional-outbox.md),
   [Event Publication](../../capabilities/event-publication.md)).

## Reading it back

- **Queries** read `orders`, `executions`, `order_events`, `command_log` and the projection
  tables directly, on oms-core or on the read-only query service (below). There is no separate read store
  ([ADR-003](../decisions/ADR-003-shared-table-cqrs.md), [Query Engine](../../framework/query-engine.md)).
- **Replay** is a lookup, not a fold: `OrderReplayService` returns the snapshot of any version and
  checks the log for gaps ([ADR-002](../decisions/ADR-002-event-sourcing.md),
  [Event Sourcing and Replay](../../capabilities/event-sourcing-and-replay.md)).
- **Order trees** use `rootOrderId` and `parentOrderId` on `orders`
  (`OrderRepository.findByRootOrderId`, `findByParentOrderId`). Every order is its own root today;
  parent and child orders are planned ([Order Grouping](../../domain/concepts/order-grouping.md)).

## Event schema versions and upcasting (SPEC-0024, SPEC-0111)

The `transaction` (command) and `order_snapshot` columns hold JSON of the models, and `Order`
ignores unknown properties, so a renamed or removed field would be lost silently when an old row is
read. Every row therefore records the schema version its JSON was written in, and every reader
brings an older row up to the current version before decoding it.

- **Column.** `order_events.schema_version INTEGER NULL` (changelog
  `014-order-events-schema-version.yaml`), mapped as `OrderEvent.schemaVersion`.
- **Current version: 2.** `OrderEventSchemaVersion.CURRENT` is the only place that knows it.
  `OrderEventAppender` stamps it on every event.
- **Rows without a version** were written before the column existed and are **version 1**. There is
  no backfill. Stored rows are never rewritten: upcasting happens on read only, and the log stays
  append-only.
- **The steps.** One pure JSON transformation per version step, applied in order to the snapshot
  before it becomes an `Order`:
  - **v1 → v2, `TxNrIsEventVersionStep` (SPEC-0111).** The snapshot's `txNr` is set to the row's
    `version`. Before SPEC-0027 a snapshot's `txNr` was an older counter; since then the two are
    equal, so the step changes nothing on rows written after it. It also sets `txNr` on a v1
    snapshot that has none.
  - **Commands.** The version covers the `transaction` column too, but v1 → v2 is the identity on
    commands. A command step comes when a command's shape changes.
- **Where the rule lives** (oms-core, `org.example.oms.service.eventlog`):
  - `SnapshotUpcasters.STEPS`, the one place steps are registered;
  - `SnapshotUpcastChain`, which validates the steps and applies them;
  - `OrderSnapshotCodec`, the production decoder and the only encoder of `order_snapshot`. It owns
    its Jackson 3 mapper and reads untyped decimals as `BigDecimal`, so an upcast tree keeps every
    digit of a price or quantity.
  - `OrderEvent.orderSnapshot` is the raw JSON (`String`), so no code can get an `Order` from a row
    without going through the codec.
  - The test-scope `StoredEventDecoder` (golden fixtures, replay harness) delegates to the codec, so
    there is no second copy of the rule.
- **Production readers.** All four read the snapshot through `OrderSnapshotCodec`:
  - replay: `OrderReplayService.replay` and `replayAt`, and so `EventLogReconciler`;
  - the event history, `GET /api/query/orders/{orderId}/events` (`OrderSnapshotDtoConverter`);
  - projection rebuild (`ProjectionRebuilder`);
  - outbox pointers, which the relay resolves from the snapshot (`OutboxPayloads`).

  For a pre-SPEC-0027 row, each of them now gives `txNr` equal to the event version. The ad hoc
  patch that `replayAt` used to apply is gone.
- **An added field needs no version.** An older build ignores it, and a bump would make it refuse the
  newer rows. `notional` (SPEC-0143) was added this way. A snapshot from before it decodes with 0, and
  `OrderReplayService.replayAt` then takes the sum over the executions in force at that version
  (`ExecutionRepository.notionalInForceAt`) for an order with `cumQty` above 0. The other readers do not
  use the field.
  - *No mixed builds.* A build from before SPEC-0143 applies fills, busts and corrections without moving
    `notional`, and the next fill on a newer build then stores and publishes a wrong `avgPx`. Stop every
    instance of the old build before upgrading; do not roll the instances one by one.
  - *After a rollback.* Changelog 031 has already run, so the next upgrade does not repair the orders the
    old build touched. With every instance stopped, and before the new build starts, run
    `UPDATE orders SET notional = 0 WHERE notional <> 0`, then the two `UPDATE` statements of changelog 031.
    The first is needed for orders whose last fill was busted meanwhile. Do not rely on the reconciler
    to find such orders: each run checks a sample.
  - *Archived market orders.* Once retention has archived a client order's market orders, their executions
    are gone from the primary. The client's `notional` stays right, but a snapshot from before
    SPEC-0143 replays with the remaining executions only, and the reconciler leaves the notional of
    such a client out.
- **Encoding of new rows.** The codec, not Hibernate's JSON mapper, writes new snapshots. Field names
  and values are the same. Only the text form of instants differs: rows written before SPEC-0111
  hold epoch-second decimals (`1796456278.761277399`), new rows hold ISO-8601 strings. Both builds
  read both forms, so a rollback is safe.
- **Refusals.**
  - *Unknown version* (below 1): `IllegalStateException`. The query API answers with the generic
    500 problem.
  - *Newer than the build* (above `CURRENT`): `UnsupportedEventSchemaVersionException`, refused
    before the JSON is parsed. Its message names the order, the event version, the stored version and
    `CURRENT`. What each reader does with it:
    - the query API answers a 500 problem with `type` `urn:oms:error:unsupported-event-schema-version`
      and the properties `storedVersion` and `currentVersion`;
    - an outbox pointer fails resolution, so the relay retries it, then dead-letters and parks it,
      and nothing is published. Redriving it is SPEC-0099;
    - a projection rebuild fails and rolls back, leaving the projection unchanged;
    - `replay` throws. A scheduled reconciliation run logs the failure.

    Such rows appear only when an older build reads the log of a newer one, for example during a
    rollback.
  - *Missing step:* a chain without a step for some version below `CURRENT`, with a step at or beyond
    `CURRENT`, or with two steps from one version fails when it is built. The codec bean then fails,
    so the application context does not start.
- **Adding a step** (a rename, a type change or a removal of an `Order` field; additive fields need
  none):
  1. Increment `OrderEventSchemaVersion.CURRENT`.
  2. Write the step (`SnapshotUpcastStep`, `fromVersion()` = the old version) and add it to
     `SnapshotUpcasters.STEPS`.
  3. Commit a golden fixture of the old shape under
     `oms-core/src/test/resources/fixtures/order-events/`.
  4. Prove the step with a test in the style of `SnapshotUpcastRecipeTest`: every fixture is upcast,
     the value is under its new name and type, and no value is lost.
  5. Document the step in this section.

## Retention and the archive replica (SPEC-0052)

- **Partitioned log.** `order_events` is partitioned by month on `time_stamp`. Its uniqueness on
  `(order_id, version)` and `(order_id, command_id)` is enforced on `order_event_keys`, which
  triggers keep in step, under the same constraint names. The write path above is unchanged.
- **Retention window.** The database holds open orders and orders closed within the retention
  period. Older closed orders are archived: verified on a logical replica that does not replicate
  deletes, then deleted here. The replica holds the full history.
- See [Retention and Archive](retention-and-archive.md).

## Read-only query service

Since SPEC-0021 the replica also serves reads: the **query service** is oms-core started with
`SPRING_PROFILES_ACTIVE=query` against the replica (compose service `oms-query`, port 8093). It
serves the whole [Query API](../../domain/interfaces/query-api.md) except the admin views, with the
same code and answers as oms-core, and also the orders archived from the primary.

**What the `query` profile switches off** (`application-query.yml`):
- Kafka (`kafka.enabled=false`: no listener, relay, dead-letter publisher or topic provisioning);
- Liquibase (the primary's oms-core migrates the replica, SPEC-0052);
- every scheduled job (`SchedulingConfig` with `@EnableScheduling` is `@Profile("!query")`), and so
  leadership: no advisory lock is ever taken;
- the command API, `/api/query/admin/**` and the `projections` actuator endpoint (404);
- end of day, partitions, retention, reconciliation and the replica connection (their flags).

**Read-only sessions.** Hikari `read-only: true` and
`connection-init-sql: SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY`. Any write, in or out of
a transaction, fails with SQLSTATE 25006.
- pgjdbc's `readOnly` alone covers only non-autocommit transactions.
- **In production,** also give the query service a database role without write privileges. Compose
  uses the replica's `postgres` user.

**`QueryProfileGuard`.** It refuses to start a query instance whose settings contradict the profile:
- `kafka.enabled`, `spring.liquibase.enabled`, `oms.replica.enabled` or `oms.end-of-day.enabled`
  true;
- `hikari.read-only` false;
- `hikari.connection-init-sql` without `READ ONLY`.

**Where settings can override the profile.**
- **Environment variables.** A real one such as `KAFKA_ENABLED=true` binds `kafka.enabled` directly
  and outranks `application-query.yml`. A compose `env_file` turns `oms-core/.env` into exactly
  that, which is why the `oms-query` container has none.
- **`oms-core/.env` as a file.** A host-native run imports it from the working directory as a
  properties file. Its keys only fill the `${…}` placeholders of `application.yml`, so it doesn't
  override the profile's literal `kafka.enabled: false`.
  - **The catch: its `DB_URL` points at the primary.** Set `DB_URL`/`DB_USER`/`DB_PASSWORD` for the
    replica as environment variables
    ([Local Docker Stack](../../infrastructure/local-docker-stack.md#host-native-runs)).
  - A query instance left on the primary still can't write, but its health is `DOWN`
    (`no-subscription`).

**Replication lag.**
- **The heartbeat.** The primary writes one row in `replication_heartbeat` every
  `oms.replica.heartbeat-interval-ms` (1 s). That is `ReplicationHeartbeat`, on every primary
  instance with the replica on, without leadership.
  - The table (changelog 022) is published with the history tables. `ReplicaSchema` runs
    `REFRESH PUBLICATION` on start, so an existing subscription picks it up.
  - **It beats only after `ReplicaSchema` has migrated and subscribed the replica** in that run. A
    change to a published table the replica lacks would stall its apply worker for every table.
  - Archiving ignores the table.
- **The health component.** On the query service, `ReplicationHealthIndicator` (component
  `replication`) reports `clock_timestamp() - beat_at` as `lagMillis`.
  - It also reads its subscription (`oms.query.subscription`, default `oms_history`) from
    `pg_stat_subscription`.
  - The group `/actuator/health/replica` shows the details: the heartbeat, `maxLagMillis`, the
    subscription, `subscriptionActive` (its apply worker runs) and a `reason`.
  - **UP:**
    - the heartbeat is within `oms.query.max-replication-lag` (`OMS_QUERY_MAX_REPLICATION_LAG`,
      default 30 s);
    - or, reason `primary-idle`: the heartbeat is older, but the apply worker runs, has applied all
      it received and heard from the primary within `oms.query.stream-silence-limit` (2 minutes).
      That is the case when only the primary's oms-core is stopped. Its database still streams,
      and the replica is in sync.
  - **DOWN:**
    - `lag-exceeded`: a stale heartbeat otherwise, including a disabled or failing subscription;
    - `no-heartbeat`;
    - `no-subscription`: the database is not the replica;
    - the exception's class, when the replica can't be read (logged at WARN at most once a minute).

    Overall health is then 503, so a load balancer stops sending reads to it.
- **The gauge.** `oms.query.replication.lag` shows the same figure in Grafana.
- **Clock skew.** The lag compares the replica's clock with the primary's, so skew between the two
  hosts adds to it or subtracts from it. A negative lag counts as in sync. Keep both hosts on NTP.
- **Why not `pg_stat_subscription.latest_end_time`?** On an idle stack it only moves with walsender
  keepalives, about every 30 s.

**Consistency.** The query service is behind the primary by the lag. A client that needs its own
change waits until the order's `eventVersion` there reaches the `eventVersion` of its command's
result.

**Schema.** The query service doesn't migrate, so it starts only once the primary's oms-core has
migrated the replica. Until then Hibernate's `validate` fails at start-up, and compose restarts it
(`restart: on-failure`).

## Not built

- **Routing reads to the query service.** oms-ui, the streaming service and the load tools read
  from oms-core.
- **Partition maintenance on the replica.** Its events after the migration stay in the default
  partition (SPEC-0052).
- Stores for quotes and quote requests: they exist as Avro schemas only
  ([Quotes](../../capabilities/quotes.md)).

The February 2026 design this page replaces is archived as
State Store Specification (February 2026), removed in SPEC-0117 (see git history).
