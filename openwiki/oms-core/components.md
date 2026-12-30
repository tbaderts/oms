---
type: architecture
title: oms-core Components
description: Component view of oms-core by layer (API, command processors, domain and state machines, persistence, messaging, archive and health), and what the default and read-only query profiles switch on and off.
tags: [oms-core, architecture, components, profiles, query-service]
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
sources:
  - id: openwiki-source-6880b887275ddfcf2001aa8f
    resource: repo://oms-core/src/main/java/org/omslab/core/admin/CommandRedriveService.java
  - id: openwiki-source-5a2c65a6d07670043a5bf67b
    resource: repo://oms-core/src/main/java/org/omslab/core/api/AdminController.java
  - id: openwiki-source-559142d697eecef039eb2fc4
    resource: repo://oms-core/src/main/java/org/omslab/core/api/CommandController.java
  - id: openwiki-source-0ca447f30d818de53f70ad6d
    resource: repo://oms-core/src/main/java/org/omslab/core/config/QueryProfileGuard.java
  - id: openwiki-source-65177261e6945ef1af5f5d5b
    resource: repo://oms-core/src/main/java/org/omslab/core/config/SchedulingConfig.java
  - id: openwiki-source-2e80da47db6d4866d7b45907
    resource: repo://oms-core/src/main/java/org/omslab/core/projection/ProjectionsEndpoint.java
  - id: openwiki-source-c235e27c86cfd836e2d81d85
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/CommandDispatcher.java
  - id: openwiki-source-86cfd1b3456c050a3290e300
    resource: repo://oms-core/src/main/java/org/omslab/core/service/leadership/Leadership.java
  - id: openwiki-source-80fda66a33b920d5784a6ec2
    resource: repo://oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java
  - id: openwiki-source-68bac3d0aa89ffc2500e4774
    resource: repo://oms-core/src/main/resources/application-query.yml
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
---

# oms-core Components

oms-core is one Spring Boot application with two runtime shapes. The **default** shape is the write
side: it takes commands, keeps orders and their event log in PostgreSQL, and publishes to Kafka. The
**query** profile (`SPRING_PROFILES_ACTIVE=query`, the `oms-query` container, SPEC-0021) runs the
same jar as a read-only query service on the archive replica. Context and containers are drawn in
the knowledge base's [C4 Model](../../oms-knowledge-base/architecture/context/c4-model.md); this page
is the level below.

## Component diagram

```mermaid
flowchart LR
  ui["oms-ui / REST clients"]:::ext
  price["oms-price-service"]:::container
  sim["oms-exchange-simulator"]:::container
  kafka(["Kafka: commands, oms_orders, oms_executions, oms_order_executions"]):::topic
  pg[("PostgreSQL primary")]:::ext
  rep[("postgres-replica")]:::ext

  subgraph api["API"]
    sec["SecurityConfig, CommandAuthorizer"]
    cc["CommandController, RedriveController"]
    qc["QueryController, OrderQueryController, ExecutionViewController"]
    ac["AdminController /api/query/admin"]
  end
  subgraph app["Application"]
    cl["CommandListener"]
    disp["CommandDispatcher + CommandRegistry"]
    procs["Processors: create, place, execution, execution lifecycle, order lifecycle"]
    sched["EndOfDayScheduler, RetentionJob, EventLogReconciler"]
  end
  subgraph domain["Domain"]
    orch["TaskOrchestrator + tasks"]
    sm["OrderStateMachines"]
    tree["TreeLock, RippleToParentTask, FanOutToChildrenTask"]
  end
  subgraph persist["Persistence"]
    repo["Repositories (JPA)"]
    app_ev["OrderEventAppender"]
  end
  subgraph msg["Messaging"]
    relay["OutboxRelay"]
    dlt["DeadLetterSender, OutboxDeadLetterPublisher"]
  end

  ui --"REST + bearer token" --> sec
  sec --"/api/command/**" --> cc
  sec --"/api/query/**" --> qc
  sim --"Kafka commands" --> kafka
  kafka --"commands / Avro *Cmd" --> cl
  cc --> disp
  cl --> disp
  sched --> disp
  disp --> procs --> orch
  disp --"REST quote, before the transaction" --> price
  orch --> sm & tree & app_ev
  app_ev --"order_events + outbox (same tx)" --> repo
  repo --"JDBC" --> pg
  qc --"JDBC" --> pg
  relay --"reads outbox" --> pg
  relay --"Kafka OrderMessage / Execution / OrderExecution (Avro)" --> kafka
  pg --"logical replication oms_history" --> rep

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
  classDef topic fill:#f5a623,stroke:#b87a14,color:#000
```

Every write enters through `CommandDispatcher`, whatever the entry point, and ends in one
transaction that holds the order, its events and its outbox rows. Published messages reach Kafka only
through the relay, after commit. The one direct write is an operator's redrive of a dead-lettered
command.

## Layers and packages

| Layer | Package(s) | What it holds |
|---|---|---|
| API | `core.api` | `CommandController` (generated `ExecuteApi`), the query controllers (generated `SearchApi` operations), `AdminController` and `RedriveController` for operators, `MetamodelController`, `GlobalExceptionHandler` (RFC 7807) |
| Security | `core.security`, `core.config.SecurityConfig` | Bearer tokens, roles per command type, account entitlements. See [Security, Roles and Entitlements](security-and-entitlements.md) |
| Intake and dispatch | `core.config.CommandListener`, `core.service.command` | Kafka decoding, `CommandRegistry`, `CommandDispatcher`, `HeldKeys`, `CommandOrigin`/`CommandContext` |
| Processors | `core.service.command`, `.place`, `.execution`, `.lifecycle` | One processor per command family, each a task pipeline. See [Command Intake and Dispatch](command-processing.md) |
| Rules and limits | `core.service.command.validation`, `core.service.limits`, `core.service.calendar` | Order rules, pre-trade limits, trading calendar. See [Validation, Limits and Trading Calendar](validation-limits-and-calendar.md) |
| Orchestration and state | `org.omslab.common.orchestration`, `org.omslab.common.state` | `TaskOrchestrator`, `TaskPipeline`, the order, cancel and execution state machines. See [Task Pipelines and State Machines](task-pipelines-and-state-machines.md) |
| Order trees | `core.service.tree` | Root-first locking, upward ripple, downward fan-out, pending-request resolution. See [Order Trees](order-trees.md) |
| Event log | `core.service.OrderEventAppender`, `OrderReplayService`, `core.service.eventlog`, `core.service.reconciliation` | Appending events with versions, upcasting stored snapshots, replay, runtime reconciliation. See [Event Log and Versioning](event-log-and-versioning.md) |
| Projections | `core.projection` | Write-path projections and their rebuild endpoint. See [Query API and Projections](query-api-and-projections.md) |
| Messaging | `core.service.OutboxRelay`, `MessagePublisher`, `core.kafka.errors` | Outbox draining and the wiring of the shared Kafka error policy (`oms-kafka-errors`). See [Outbox and Kafka Publishing](outbox-and-kafka-publishing.md) |
| Operations | `core.admin` | Outbox and dead-letter views, redrive and its audit. See [Kafka Error Policy](../integrations/kafka-error-policy-and-dead-letters.md) |
| Archive and health | `core.archive`, `core.health` | Partition maintenance, retention, replica schema set-up, replication heartbeat and lag. See [Persistence and Archiving](persistence-and-archiving.md) |
| Instance roles | `core.service.leadership` | Advisory-lock roles so several instances can run side by side (SPEC-0048) |
| Jobs | `core.service.endofday` | Order expiry and end-of-day close per venue, dispatched as commands |

Unless it says `org.omslab.common`, a package is under `org.omslab`, for example
`org.omslab.core.api`.

## Instance roles

Several oms-core instances may run against one database (SPEC-0048). Work that must happen once,
such as draining the outbox or running a scheduled job, belongs to a **role**. `Leadership` takes each
role as a session-level PostgreSQL advisory lock on its own connection, outside the pool. If an
instance dies, PostgreSQL drops its session and the lock, and another instance takes the role on its
next attempt. Command processing needs no role: the row locks keep concurrent writers correct.

## The default and query profiles

The query profile turns the write side off. `application-query.yml` sets the switches, and
`QueryProfileGuard` refuses to start when a switch is overridden the wrong way, for example by
`KAFKA_ENABLED=true` in an environment file, which would outrank the profile file.

| Part | Default | `query` |
|---|---|---|
| `/api/command/**`, `/api/query/admin/**` | on | off (`@Profile("!query")`) |
| `/api/query/**` orders, executions, events, command log | on | on |
| Kafka listener and `OutboxRelay` | when `kafka.enabled=true` | off, guard enforces `kafka.enabled=false` |
| Liquibase migrations | on | off, guard enforces |
| `@Scheduled` jobs (relay poll, partitions, retention, reconciliation, end of day, instrument sync) | on | off (`SchedulingConfig` is `!query`) |
| Projection rebuild actuator endpoint | on | off |
| Datasource | read-write | read-only sessions: `SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY` |
| Health | leadership and others | adds `replication` (lag, heartbeat, subscription) at `/actuator/health/replica` |
| `service.name` | `oms-core` | `oms-query` |

Making the whole session read-only matters: `hikari.read-only` alone only marks transactions
read-only in pgjdbc, so an autocommit write could still slip through.

Related: [System Overview](../architecture/system-overview.md),
[Local Stack and Configuration](../operations/local-stack-and-configuration.md).
