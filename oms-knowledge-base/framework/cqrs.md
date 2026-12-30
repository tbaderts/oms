---
type: Architecture
title: "CQRS"
description: "How the OMS separates commands from queries: two code paths on shared tables, what each side may do, how fresh a read is, read-your-writes with eventVersion, and the read-only query service on the replica."
tags: [cqrs, query, command-processing, consistency, replica, read-model]
status: stable
updated: "2026-12-28T22:52:13Z"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:52:13Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderQueryService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ExecutionQueryService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderExecutionProjectionQueryService.java"
  - resource: "repo:oms-core/src/main/resources/application-query.yml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/QueryProfileGuard.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/architecture/CommandQuerySeparationArchitectureTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryProfileIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryServiceReplicaIntegrationTest.java"
relations:
  specifies: [/capabilities/order-query.md]
  decidedBy: [ADR-003]
---
# CQRS

The OMS separates commands from queries in its APIs, models and code, but both use the same tables. There is
no separate read store to keep in step. A second instance of oms-core can serve the same queries from a
replica.

```mermaid
flowchart LR
  C["Command API<br/>and commands topic"] --> CP["Dispatcher, processors,<br/>pipelines"]
  CP --> P[("Primary database")]
  P --> QS["Query services<br/>in oms-core"]
  P -->|"logical replication"| R[("Replica")]
  R --> QR["oms-query<br/>same query code, read-only"]
```

## Command side and query side

What belongs to each side, and what it may do.

| | Command side | Query side |
|---|---|---|
| Contract | `oms-cmd-api.yml`, topic `commands` | `oms-query-api.yml` |
| Entry | `CommandController`, `CommandListener`, scheduled jobs | `QueryController`, `OrderQueryController`, `ExecutionViewController` and others |
| Code | `CommandDispatcher`, processors, task pipelines | `OrderQueryService`, `ExecutionQueryService`, `OrderEventReadService`, `CommandLogReadService`, `OrderExecutionProjectionQueryService` |
| Transaction | Read-write, one per command | Read-only |
| Answer | `CommandResult`: ids, status and version, not the order | Orders, executions, events, logs |

A query never changes state and never calls a command processor. `CommandQuerySeparationArchitectureTest`
checks this (policy P-09). The reasons for shared tables are in
[ADR-003](../architecture/decisions/ADR-003-shared-table-cqrs.md).

## Read models

Queries read three kinds of tables.

- **Write tables**: `orders`, `executions`, `order_events` and `command_log` are read as they are.
- **Projection**: `order_execution_projection` holds each execution with the order as of that fill. It is
  written in the command's transaction, so it is never behind the order. See
  [Projections](../architecture/concepts/projections.md).
- **Consumer copies**: the trade blotter and other consumers build their own view from the Kafka topics.

## How fresh a read is

How soon a committed change is visible depends on where it is read.

| Read from | Sees a change |
|---|---|
| Query API on oms-core | At once after the commit |
| Query API on oms-query | After the replication lag |
| Kafka topics, trade blotter | After the relay has published it |

The two searches read their rows and their total in one snapshot (isolation `REPEATABLE_READ`), so a page and
its count agree.

## Read your own write

A client that must see its own change compares versions. An applied command answers with `eventVersion`, the
version of the event it appended. Every order in a query answer carries its own `eventVersion`. The client reads
again until the order's version is at least the command's. This works on oms-core and on oms-query.

The same number guards the next command: sent as `expectedVersion`, it makes the OMS refuse a command that was
decided on an older version of the order.

## Read-only query service

**oms-query** is the same build as oms-core, started with the profile `query` against the replica (port 8093
in the compose stack). It serves the Query API without the admin operations, and it still has the orders that
retention has deleted from the primary.

- It has no command API, Kafka clients, database migration or scheduled jobs.
- Every database session is read-only. A statement that writes fails.
- `QueryProfileGuard` stops the start-up when a setting contradicts the profile.
- Its health turns DOWN when the replica is more than 30 s behind (`oms.query.max-replication-lag`).

Settings, health reasons and the replication heartbeat are on
[State Store](../architecture/concepts/state-store.md#read-only-query-service).

## Known gaps

- oms-ui, the streaming service and the load tools read from oms-core, not from oms-query.
- The replica gets no new monthly partitions; its newer events are in the default partition.

## Related

- [Core Architecture](core-architecture.md), [Query Engine](query-engine.md)
- [Command API](../domain/interfaces/command-api.md), [Query API](../domain/interfaces/query-api.md)
- [Order Query](../capabilities/order-query.md)
