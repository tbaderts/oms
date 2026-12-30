---
aliases: [oms-framework/oms-state-store]
type: Architecture
title: "State Store"
description: "Which PostgreSQL tables oms-core keeps its state in (orders, executions, order_events, command_log, outbox, projections), what one command writes, and how the read-only query service runs on the replica."
tags: [state-store, persistence, tables, postgresql, replica, query-service]
status: stable
updated: "2026-12-28T23:01:28Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/commandlog/CommandLogWriter.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/Projection.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/db.changelog-master.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/OrderEventAppenderTest.java"
  - resource: "repo:oms-core/src/main/resources/application-query.yml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/QueryProfileGuard.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/health/ReplicationHealthIndicator.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ReplicationHeartbeat.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryServiceReplicaIntegrationTest.java"
relations:
  specifies: [/capabilities/order-query.md, /capabilities/retention-and-archive.md]
  decidedBy: [ADR-002, ADR-003]
---
# State Store

oms-core keeps its state in one PostgreSQL database, with a schema managed by Liquibase. A command that
changes an order writes the order, its event, projections, messages and log row in one transaction, so these
tables cannot disagree.

## Tables

What each table holds and where it is described.

| Store | Table | What it holds | Detail |
|---|---|---|---|
| Current state | `orders` | The order as it is now. `tx_nr` is the version of its latest event and its optimistic lock | [Order](../../domain/model/order.md) |
| Executions | `executions` | One row per execution, unique on order and execution id | [Execution](../../domain/model/execution.md) |
| Event log | `order_events`, `order_event_keys` | One row per change with a full snapshot; the unique keys | [Event Log](../../framework/event-log.md) |
| Command log | `command_log` | Every command and its outcome | [Command Log](../../domain/model/command-log.md) |
| Outbox | `outbox` | Messages to publish, deleted once sent | [Outbox Message](../../domain/model/outbox-message.md) |
| Projections | `order_execution_projection` | Read models that can be rebuilt from the log | [Projections](projections.md) |
| Held trees | `held_command_keys` | Order trees that wait behind a dead-lettered command | [Kafka Messaging](../patterns/kafka-messaging.md#held-behind-a-dead-letter) |
| Reference data and limits | `instrument` and others | Tradable instruments, accounts, pre-trade limits | [Reference Data](../../domain/model/reference-data.md) |

The database holds open orders and orders closed within the retention period. Older ones are on the replica only
([Retention and Archive](retention-and-archive.md)).

## What one command writes

The processor locks the order's tree and runs its pipeline. `OrderEventAppender` appends the event and stages
the outbox rows. The projections add their rows, and the command log records the command as applied. The commit
makes all of it visible at once. The steps are on
[Core Architecture](../../framework/core-architecture.md#path-of-one-command), the locks on
[Transaction Handling](../patterns/transaction-handling.md).

## Event schema versions and upcasting

[Event Sourcing](event-sourcing.md#schema-versions-of-stored-events) describes both. The steps
[after a rollback](event-sourcing.md#after-a-rollback-repair-the-notional), which changelog 031 mentions, are there too.

## Read-only query service

The **query service** is oms-core started with `SPRING_PROFILES_ACTIVE=query` against the replica (compose
service `oms-query`, port 8093). It serves the [Query API](../../domain/interfaces/query-api.md) without the
admin views, and also has the orders archived from the primary. What it means for a reader is on
[CQRS](../../framework/cqrs.md#read-only-query-service). This section is about running it.

`application-query.yml` switches off:

- Kafka: no listener, relay, dead-letter publisher or topic creation;
- Liquibase: the primary's oms-core migrates the replica;
- scheduled jobs, and so the leadership locks;
- the command API, the admin views and the `projections` endpoint, which answer 404;
- partitions, retention, reconciliation and the replica connection.

`QueryProfileGuard` stops the start-up when `kafka.enabled`, `spring.liquibase.enabled`, `oms.replica.enabled`
or `oms.end-of-day.enabled` is true, or when the connection pool is not read-only. The pool opens every session
with `SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY`, so any write fails with SQLSTATE 25006. In
production, also use a database role without write privileges.

## Configuring a query instance

Three things to know when starting one.

- **Environment variables win over the profile.** `KAFKA_ENABLED=true` would switch Kafka on, and the guard
  then refuses to start. The `oms-query` container therefore gets no `env_file`.
- **`oms-core/.env` points at the primary.** For a host-native run, set `DB_URL`, `DB_USER` and `DB_PASSWORD`
  for the replica as environment variables
  ([Local Docker Stack](../../infrastructure/local-docker-stack.md#host-native-runs)). An instance left on the
  primary cannot write, but reports DOWN with `no-subscription`.
- **The replica must be migrated first.** The query service does not migrate. Until the primary's oms-core has
  done it, the schema check fails at start-up and compose restarts the container.

## Replication lag and health

The primary writes a heartbeat row every second (`ReplicationHeartbeat`, `oms.replica.heartbeat-interval-ms`).
On the query service, `ReplicationHealthIndicator` reports the age of that row at `/actuator/health/replica`,
and the gauge `oms.query.replication.lag` shows it in Grafana.

| Status | Reason | Meaning |
|---|---|---|
| UP | | The heartbeat is at most 30 s old (`oms.query.max-replication-lag`) |
| UP | `primary-idle` | It is older, but the replica has applied all it received and heard from the primary within 2 minutes (`oms.query.stream-silence-limit`). This happens when only the primary's oms-core is stopped |
| DOWN | `lag-exceeded` | It is older, and the replica is not in step |
| DOWN | `no-heartbeat` | No heartbeat row has arrived |
| DOWN | `no-subscription` | The database is not the replica |
| DOWN | an exception's class name | The replica cannot be read |

DOWN makes the overall health 503, so a load balancer stops sending reads. The lag compares two clocks: keep
both hosts on NTP. The primary beats only after it has migrated and subscribed the replica in this run.

## Known gaps

- oms-ui, the streaming service and the load tools read from oms-core, not from the query service.
- The replica gets no new monthly partitions; its newer events are in the default partition.
- Quotes and quote requests have no store; they exist only as Avro schemas ([Quotes](../../capabilities/quotes.md)).

## Related

- [Event Sourcing](event-sourcing.md), [CQRS](../../framework/cqrs.md)
- [ADR-003 CQRS on shared tables](../decisions/ADR-003-shared-table-cqrs.md)
