---
aliases: [architecture/oms-core]
type: Component
title: "oms-core"
description: "The command and query service of the OMS: what it owns, its packages and command processors, its run profiles (oms-core and the read-only oms-query), and which page describes each part."
tags: [component, spring-boot, core, command-service, query-service, packages]
status: stable
updated: "2026-12-28T23:21:34Z"
component: "oms-core"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/OmsApplication.java"
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/resources/application-query.yml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandRegistry.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/architecture/ArchitectureRules.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/architecture/LayeringArchitectureTest.java"
relations:
  dependsOn: [/architecture/context/oms-contracts.md, /architecture/context/price-service.md]
  decidedBy: [ADR-002, ADR-003, ADR-004, ADR-005, ADR-007, ADR-008]
---
# oms-core

oms-core is the service that owns the orders. It applies every command, keeps the order state and
the event log, publishes changes to Kafka through the outbox, and answers queries. No other service
writes to its database.

It runs on port 8090, on Java 25 and Spring Boot 4.1 with Spring Data JPA, Liquibase, PostgreSQL and
Spring Kafka with Avro. Its place among the other services is in the [C4 Model](c4-model.md).

## Responsibilities of oms-core

| It does | Described in |
|---|---|
| Takes commands over REST and from the topic `commands`, once each | [Command API](../../domain/interfaces/command-api.md), [Idempotence](../concepts/idempotence.md) |
| Runs each command as a task pipeline in one transaction | [Core Architecture](../../framework/core-architecture.md), [Task Orchestrator](../../framework/task-orchestrator.md) |
| Validates orders and state changes | [Validation Engine](../../framework/validation-engine.md), [State Machine](../../framework/state-machine.md) |
| Appends every change to the event log | [Event Log](../../framework/event-log.md) |
| Stores orders, executions and projections | [State Store](../concepts/state-store.md), [Projections](../concepts/projections.md) |
| Publishes to `oms_orders`, `oms_executions` and `oms_order_executions` | [Message API](../../domain/interfaces/message-api.md) |
| Answers searches and reads | [Query API](../../domain/interfaces/query-api.md), [Query Engine](../../framework/query-engine.md) |
| Expires and closes orders, archives old ones | [Order Expiry and Close](../../capabilities/order-expiry-and-close.md), [Retention and Archive](../concepts/retention-and-archive.md) |

What the service can do for its users is listed in the
[capabilities](../../capabilities/index.md).

## Packages of oms-core

The code is in `org.omslab.core`; the generic framework (pipelines, state machine engine) is in
`org.omslab.common`.

| Package | Holds |
|---|---|
| `api`, `api/metamodel` | REST controllers for commands, queries, administration and the UI's metamodel |
| `security` | Roles, token mapping, account entitlements |
| `config`, `kafka` | Spring configuration, the command listener, the Kafka error-policy wiring |
| `service/command` | The command dispatcher, the command registry, order creation and its rules |
| `service/place`, `service/lifecycle`, `service/execution` | Placement, lifecycle commands, fills and their corrections |
| `service/tree` | Locking of an order tree and the effects of a market order on its client order |
| `service` | Event appender, replay, outbox relay, query services |
| `service/limits`, `service/calendar`, `service/sla` | Pre-trade limits, trading calendars, order SLA timers |
| `service/endofday`, `service/reconciliation`, `service/leadership` | Expiry and close jobs, the check of the event log, one runner across instances |
| `service/commandlog`, `service/eventlog` | The command log and the reading of the event log |
| `service/notice`, `service/metrics` | Notices on orders, order-flow metrics |
| `projection`, `archive`, `admin` | Read models, archiving and the replica, outbox and dead-letter administration |
| `model`, `repository`, `mapper`, `health` | JPA entities, repositories, MapStruct mappers, health indicators |

`LayeringArchitectureTest` and its neighbours in the test package `architecture` check the rules
between these packages.

## Command processors

Each command type has one entry in the `CommandRegistry`, which names its processor and the role that
may send it.

| Processor | Commands |
|---|---|
| `OrderCreateCommandProcessor` | create an order |
| `OrderPlaceCommandProcessor` | place a market order for a client order |
| `OrderLifecycleCommandProcessor` | accept, reject, cancel, replace, expire, close and their requests |
| `ExecutionCommandProcessor` | record a fill |
| `ExecutionLifecycleCommandProcessor` | bust, whack or correct a fill |

`GET /api/query/me` tells callers which commands their roles allow
([Caller entitlements](../../domain/interfaces/query-api.md#caller-entitlements)).

## Run profiles: oms-core and oms-query

One image runs in two roles:
- **Default profile** (`oms-core`, port 8090): commands, queries, the relay and the scheduled jobs,
  on the primary database. Several instances can run side by side; the relay
  runs on the one that holds the role `OUTBOX_RELAY`; end of day, archiving, partition maintenance, the
  event-log check and the instrument sync run on the one that holds `SCHEDULER`.
- **Profile `query`** (`oms-query`, port 8093): the query API only, on the archive replica. Kafka,
  the jobs and the migrations are off. `QueryProfileGuard` refuses to start it with Kafka, the migrations,
  the replica set-up or end of day switched on, or with a writable connection; it does not check the other
  jobs. It also answers for archived orders
  ([read-only query service](../concepts/state-store.md#read-only-query-service)).

At startup the default profile migrates the database with Liquibase and creates its Kafka topics
with 6 partitions each.
