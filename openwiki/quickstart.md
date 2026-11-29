---
type: quickstart
title: OMS Quickstart
description: Entry point to the OMS repository wiki. Covers what the order management system is, which modules it contains, how to build, run and test it, and where to read next for any task.
tags: [quickstart, overview, onboarding, navigation]
verified:
  - by: openwiki/0.5.1
    at: 2026-11-28T15:24:01.330Z
sources:
  - id: openwiki-source-18fdeaac7d12c7b7f20e3a74
    resource: repo://build.gradle
  - id: openwiki-source-b79fbbd921df689b4bbdc82f
    resource: repo://docker-compose.yml
  - id: openwiki-source-1bcb9e7d847c4fe66c524d74
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/OrderCreateCommandProcessor.java
  - id: openwiki-source-27b893143713c25410bf167a
    resource: repo://oms-core/src/main/java/org/example/oms/service/lifecycle/LifecycleAction.java
  - id: openwiki-source-54c14dd8084d641f0557db65
    resource: repo://oms-exchange-simulator/README.md
  - id: openwiki-source-12eccab9eb2d86aae390f578
    resource: repo://settings.gradle
generated: { by: "claude-code", at: "2026-11-28T15:24:01.330Z" }
---

# OMS Quickstart

The **OMS** is a Java 25 / Spring Boot 4 order management system built on event sourcing, CQRS and
a transactional outbox to Kafka. Clients create orders over REST. A simulated exchange acknowledges
and fills them over Kafka. Live blotters in a React UI show the result as it happens.

## Modules

| Module | What it is | Port |
|---|---|---|
| `oms-contracts` | OpenAPI specs and Avro schemas, and the models generated from them. The only home of contracts | — |
| `oms-core` | Command and query service: event log, outbox, end of day, archiving | 8090 |
| `oms-streaming-service` | Live blotter streams over RSocket/WebSocket | 8092 / 7000 |
| `oms-exchange-simulator` | Simulated FIX-style venue over Kafka | 8094 |
| `oms-price-service` | Market data: Alpha Vantage within a budget, end-of-day fallback | 8098 |
| `oms-ui` | React admin SPA and its thin Spring Boot shell | 8080 |
| `mission-control` | Load runs with end-to-end latency figures | 8097 |
| `oms-knowledge-base` | Requirements, domain, ADRs, patterns (OKF bundle) | — |
| `specs` | Spec tickets, policies and the gate CLI | — |
| `tools` | KB checker, retrieval evals, REST templates, Stooq converter, `rsc` | — |

The knowledge server that serves `oms-knowledge-base` to AI assistants lives in a separate
repository, `knowledge-server`.

## Build, run, test

```bash
./gradlew buildAll           # every module (composite build); testAll / cleanAll / bootJarAll also exist
docker compose up -d         # whole stack + Kafka, Postgres (+ replica), LGTM observability
#   UI http://localhost:8080 · Swagger http://localhost:8090/swagger-ui.html · Grafana http://localhost:3000

cd oms-core && ./gradlew bootRun      # host-native; KAFKA_ENABLED=false by default
cd oms-core && ./gradlew check        # tests (Testcontainers: needs Docker)
```

Most service images copy a prebuilt jar, so build before `docker compose up --build`. The details
are in [Local Stack and Configuration](operations/local-stack-and-configuration.md).

## How an order flows

1. `POST /api/command/execute` with an `OrderCreateCmd`.
2. oms-core validates the order and persists it as **UNACK**. It appends `order_events` v1 and stages
   an outbox row, all in one transaction.
3. The outbox relay publishes an `OrderMessage` to `oms_orders`.
4. The exchange simulator answers on `commands` with `OrderAcceptCmd` (state LIVE) and one or more
   `ExecutionCreateCmd` fills (cumQty, avgPx, then FILLED).
5. The streaming service pushes each change to the UI. At end of day, finished orders are closed.
   After 30 days they are archived to the replica.

The full picture is in [System Overview](architecture/system-overview.md).

## Where to go for…

| Task | Read |
|---|---|
| Understand the architecture and services | [System Overview](architecture/system-overview.md) |
| Change an API, Avro schema or generated model | [Build and Shared Contracts](architecture/build-and-contracts.md) |
| Add or change a command, or debug a 400/409/501 | [Command Intake and Dispatch](oms-core/command-processing.md) |
| Change order or fill behaviour, states, end of day | [Order Lifecycle and Execution Processing](oms-core/order-and-execution-flows.md) |
| Write a pipeline task or change a state machine | [Task Pipelines and State Machines](oms-core/task-pipelines-and-state-machines.md) |
| Event log, versions, `expectedVersion`, replay, reconciliation | [Event Log, Versioning and Replay](oms-core/event-log-and-versioning.md) |
| Kafka publishing, ordering, stuck outbox rows | [Transactional Outbox and Kafka Publishing](oms-core/outbox-and-kafka-publishing.md) |
| Search filters, metamodel, projections | [Query API, Metamodel and Projections](oms-core/query-api-and-projections.md) |
| Schema migrations, partitions, replica, retention, leadership | [Persistence, Partitioning and Archiving](oms-core/persistence-and-archiving.md) |
| Retries, dead-letter topics, the admin API | [Kafka Error Policy and Dead Letters](integrations/kafka-error-policy-and-dead-letters.md) |
| The simulated venue's rules | [Exchange Simulator](services/exchange-simulator.md) |
| Live blotter streaming | [Streaming Service](services/streaming-service.md) |
| Quotes, instruments, Alpha Vantage budget | [Price Service](services/price-service.md) |
| The React UI, order entry, operator views | [OMS UI](services/oms-ui.md) |
| Ports, env vars, feature flags | [Local Stack and Configuration](operations/local-stack-and-configuration.md) |
| Metrics, logs, traces, dashboards | [Observability](operations/observability.md) |
| Which tests exist and how to run them | [Testing Strategy](testing/testing-strategy.md) |
| Load runs and other tooling | [Mission Control and Developer Tools](tools/mission-control-and-dev-tools.md) |
| How changes are made (spec tickets, policies, knowledge base) | [Spec-Driven Development Workflow](workflows/spec-driven-development.md) |

## Conventions worth knowing

- **Contracts first.** Edit `oms-contracts`, rebuild, and never hand-write generated models.
- **Jackson 3** (`tools.jackson.databind`) in services. Lombok and MapStruct throughout.
- **Every order change appends an event.** The event log's unique `(order_id, version)` key is the
  optimistic lock.
- **Never publish to Kafka directly.** Stage through `OrderEventAppender`.
- **Schema changes are new Liquibase changesets.** Hibernate only validates the schema.
- **Git.** Work happens on `main` with Conventional Commits naming the spec ticket.
- **Code comments cite `SPEC-NNNN`.** Look in `specs/changes` or `specs/archive` for the reasoning.
