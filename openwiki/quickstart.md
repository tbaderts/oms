---
type: quickstart
title: OMS Quickstart
description: Entry point to the OMS repository wiki. Covers what the order management system is, which modules it contains, how to build, run and test it, and where to read next for any task.
tags: [quickstart, overview, onboarding, navigation]
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
sources:
  - id: openwiki-source-18fdeaac7d12c7b7f20e3a74
    resource: repo://build.gradle
  - id: openwiki-source-b79fbbd921df689b4bbdc82f
    resource: repo://docker-compose.yml
  - id: openwiki-source-7fbbf8d703cc1c0b13fa4293
    resource: repo://oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java
  - id: openwiki-source-ca683493d30712e7860111b7
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/OrderCreateCommandProcessor.java
  - id: openwiki-source-fbb775e22daaf1e20ef50e6c
    resource: repo://oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java
  - id: openwiki-source-54c14dd8084d641f0557db65
    resource: repo://oms-exchange-simulator/README.md
  - id: openwiki-source-23775c3de52f3ab95a13cb8b
    resource: repo://README.md
  - id: openwiki-source-12eccab9eb2d86aae390f578
    resource: repo://settings.gradle
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
---

# OMS Quickstart

**OMSLab** is an open-source order management system (OMS) built on Java 25 and Spring Boot 4.1, with
event sourcing, CQRS and a transactional outbox to Kafka. Signed-in clients create orders over REST. A simulated exchange acknowledges
and fills them over Kafka. Live blotters in a React UI show the result as it happens.

It is also a platform for AI-augmented development: non-trivial changes go through spec tickets in
`specs/`, and `oms-knowledge-base` is served to AI assistants over MCP. See
[Spec-Driven Development Workflow](workflows/spec-driven-development.md).

## Modules

The Gradle build is a composite: each module is its own build and must also build alone. The root
`settings.gradle` includes `oms-contracts`, `oms-kafka-errors`, `oms-core`, `oms-streaming-service`,
`oms-exchange-simulator`, `oms-ui` and `oms-price-service`.

| Module | What it is | Port |
|---|---|---|
| `oms-contracts` | OpenAPI specs and Avro schemas, and the models generated from them. The only home of contracts | — (library) |
| `oms-kafka-errors` | The Kafka error policy (classify, retry, dead-letter), a library the Kafka services share | — (library) |
| `oms-core` | Command and query service: limits, state machine, event log, outbox, end of day, archiving | 8090 |
| `oms-query` (compose service) | The same oms-core jar in profile `query`: read-only query API on the archive replica | 8093 |
| `oms-streaming-service` | Live blotter streams over RSocket/WebSocket | 8092 / 7000 |
| `oms-exchange-simulator` | Simulated FIX-style venue over Kafka | 8094 |
| `oms-price-service` | Market data: Alpha Vantage within a budget, end-of-day fallback | 8098 |
| `oms-ui` | React admin SPA and its thin Spring Boot shell | 8080 |
| `mission-control` | Load runs with end-to-end latency figures. Runs on the host, not in compose | 8099 |
| `oms-knowledge-base` | Requirements, domain, ADRs, patterns (OKF bundle) | — |
| `specs` | Spec tickets, policies and the gate CLI | — |
| `tools` | Knowledge-base and documentation checkers, evaluation datasets, REST templates, Stooq converter, `rsc` | — |

A second oms-core (`oms-core-2`, port 8095) starts only with the compose profile `two-instances`.

The knowledge server that serves `oms-knowledge-base` and this wiki to AI assistants, and the
developer cockpit, live in separate repositories (`knowledge-server`, `developer-cockpit`). The
hand-maintained context and container diagrams are in
`oms-knowledge-base/architecture/context/c4-model.md`.

## Build, run, test

```bash
./gradlew buildAll           # every module: compile, package, unit tests (no Docker)
./gradlew checkAll           # every test, oms-core's integration tests included (needs Docker)
docker compose up -d         # whole stack: services, Kafka, Postgres (+ replica), Keycloak, LGTM observability
docker compose up -d --build oms-core   # rebuild and restart one service
#   UI http://localhost:8080 · Swagger http://localhost:8090/swagger-ui.html · Grafana http://localhost:3000

cd oms-core && ./gradlew bootRun      # host-native; KAFKA_ENABLED=false by default
cd oms-core && ./gradlew test         # unit tests of one module
cd oms-ui/frontend && npm test && npm run lint
```

`buildAll` runs each build's `assemble` and `test` task; `checkAll` runs `check` everywhere, which in
oms-core includes the Testcontainers integration tests (a running Docker daemon, ~11 min). `bootRun`
needs PostgreSQL, Keycloak and, for the outbox relay and command listener, Kafka with the Schema
Registry — start them first with `docker compose up -d postgres broker schema-registry keycloak`.

Sign in to the UI as `trader-1` (password `trader-1`), or as `ops-1` (password `ops-1`) for the
operations tabs. These are development users in Keycloak (http://localhost:8180).

The command and query APIs need a bearer token:

```bash
TOKEN=$(curl -s -u oms-dev-tools:dev-tools-secret -d grant_type=client_credentials \
  http://localhost:8180/realms/oms/protocol/openid-connect/token | jq -r .access_token)
curl -H "Authorization: Bearer $TOKEN" "http://localhost:8090/api/query/search?size=5"
```

Most service images copy a prebuilt jar, so build before `docker compose up --build`. The details
are in [Local Stack and Configuration](operations/local-stack-and-configuration.md).

## How an order flows

1. A client sends `POST /api/command/execute` with an `OrderCreateCmd` and a bearer token.
2. oms-core checks the caller's role and the account's pre-trade limits, validates the order and
   persists it as **UNACK**. It appends `order_events` v1 and stages an outbox row, all in one
   transaction.
3. The outbox relay publishes an `OrderMessage` to `oms_orders`.
4. The exchange simulator answers on `commands` with `OrderAcceptCmd` (state LIVE) and one or more
   `ExecutionCreateCmd` fills (cumQty, avgPx, then FILLED).
5. The streaming service pushes each change to the UI. At end of day, finished orders are closed.
   After 30 days they are archived to the replica.

A desk-worked order is a **client order** (leg `CLI`) that never goes to the venue; the desk places
**market orders** from it with `OrderPlaceCmd`, and their fills ripple up to it. See
[Order Trees](oms-core/order-trees.md).

The full picture is in [System Overview](architecture/system-overview.md).

## Where to go for…

| Task | Read |
|---|---|
| Understand the architecture and services | [System Overview](architecture/system-overview.md) |
| Find your way around oms-core's packages, or the query profile | [oms-core Components](oms-core/components.md) |
| Change an API, Avro schema or generated model | [Build and Shared Contracts](architecture/build-and-contracts.md) |
| Add or change a command, or debug a refused one | [Command Intake and Dispatch](oms-core/command-processing.md) |
| Tokens, roles, and which accounts a caller may see | [Security and Entitlements](oms-core/security-and-entitlements.md) |
| Order validation, pre-trade limits, trading days and expiry | [Validation, Limits and Calendar](oms-core/validation-limits-and-calendar.md) |
| Change order or fill behaviour, states, cancel/replace, busts and corrections, end of day | [Order Lifecycle and Execution Processing](oms-core/order-and-execution-flows.md) |
| Client and market orders, placement, ripple and fan-out, the root lock | [Order Trees](oms-core/order-trees.md) |
| Write a pipeline task or change a state machine | [Task Pipelines and State Machines](oms-core/task-pipelines-and-state-machines.md) |
| Event log, versions, `expectedVersion`, replay, reconciliation | [Event Log, Versioning and Replay](oms-core/event-log-and-versioning.md) |
| Kafka publishing, ordering, stuck outbox rows | [Transactional Outbox and Kafka Publishing](oms-core/outbox-and-kafka-publishing.md) |
| Search filters, one order or a tree, the query service, metamodel, projections | [Query API, Metamodel and Projections](oms-core/query-api-and-projections.md) |
| Schema migrations, partitions, replica, replication lag, retention, leadership | [Persistence, Partitioning and Archiving](oms-core/persistence-and-archiving.md) |
| Which topic carries what, retries, dead-letter topics, the admin API | [Kafka Error Policy and Dead Letters](integrations/kafka-error-policy-and-dead-letters.md) |
| The simulated venue's rules | [Exchange Simulator](services/exchange-simulator.md) |
| Live blotter streaming | [Streaming Service](services/streaming-service.md) |
| Quotes, instruments, Alpha Vantage budget | [Price Service](services/price-service.md) |
| The React UI, order entry, operator views | [OMS UI](services/oms-ui.md) |
| Ports, env vars, feature flags | [Local Stack and Configuration](operations/local-stack-and-configuration.md) |
| Metrics, logs, traces (pipeline and task spans), dashboards, alerts | [Observability](operations/observability.md) |
| Which tests exist and how to run them | [Testing Strategy](testing/testing-strategy.md) |
| Load runs, the developer cockpit, the knowledge server and other tooling | [Mission Control and Developer Tools](tools/mission-control-and-dev-tools.md) |
| How changes are made (spec tickets, policies, knowledge base) | [Spec-Driven Development Workflow](workflows/spec-driven-development.md) |

## Conventions worth knowing

- **Contracts first.** Edit `oms-contracts`, rebuild (`cd oms-contracts && ./gradlew build`), and
  never hand-write generated models.
- **Jackson 3** (`tools.jackson.databind`) in services. Lombok and MapStruct throughout.
- **Every order change appends an event.** The event log's unique `(order_id, version)` key is the
  optimistic lock.
- **Never publish to Kafka directly.** Stage through `OrderEventAppender`.
- **Lock the tree's root first.** Any change to an order goes through `TreeLock`, so writes to one
  order tree are serialised.
- **Schema changes are new Liquibase changesets.** Hibernate only validates the schema.
- **Git.** Work happens on `main` with Conventional Commits naming the spec ticket.
- **Code comments cite `SPEC-NNNN`.** Look in `specs/changes` or `specs/archive` for the reasoning.
