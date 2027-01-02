<p align="center">
  <img src=".github/readme/omslab-banner.svg" alt="OMSLab: an open-source order management system for AI-augmented development" width="100%">
</p>

<p align="center">
  <a href="#quick-start">Quick start</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#modules">Modules</a> ·
  <a href="#observability">Observability</a> ·
  <a href="#documentation">Documentation</a> ·
  <a href="#development-workflow">Development workflow</a> ·
  <a href="#license">License</a>
</p>

> **Status: experimental.** OMSLab is a showcase and a place to learn. It trades only against a
> simulated venue, and its APIs and data formats can change with every release. It is not for live
> trading. What each release contains is in the [changelog](CHANGELOG.md).

## Overview

OMSLab is an open-source order management system for securities trading, and a platform for
AI-augmented development: a place to find out what frontier models can do on a serious codebase. It
is built as a set of Spring Boot services around one event-sourced core. Every order change is a
command. It runs through a state machine and a task pipeline, and it commits the new state, an event
and an outbox row in one database transaction. Everything downstream reads those events: the venue,
the live blotter, the dashboards.

**What it does today**

- **Order capture and validation.** Orders are created over REST or Kafka. Declarative order rules
  check them against instrument and account reference data and against pre-trade limits per
  account: order quantity, notional and open exposure.
- **The full order lifecycle.** Orders go through accept, reject, cancel (direct or by request) and
  replace, which amends quantity and price. Day and session orders expire by a per-venue trading
  calendar, and finished orders close at end of day.
- **Executions.** Fills are applied with exact quantity arithmetic, plus busts, whacks and
  corrections. Duplicate deliveries are refused by command id and by `execId`.
- **Event sourcing.** Each order has an append-only `order_events` log with versions. Orders can be
  replayed as of any version, and older snapshots are upcast.
- **Reliable publication.** A transactional outbox is drained in order by a leader-elected relay.
  Rows that keep failing are parked and can be redriven, as can dead-lettered commands.
- **Queries.** A contracted search API covers orders, executions, order trees, event history and
  the command log. A read-only query service runs on a logical replica.
- **Real-time streaming.** RSocket over WebSocket sends a snapshot followed by live events,
  filtered and entitled per subscriber.
- **Security.** OAuth2 bearer tokens come from Keycloak, with roles per command type and account
  entitlements on order and execution reads.
- **A simulated venue** accepts and fills market orders at reference prices from a budgeted market
  data provider.
- **Observability end to end.** OpenTelemetry traces, metrics and logs go to Grafana's LGTM stack,
  with provisioned dashboards and alert rules.

## Architecture

<p align="center">
  <img src=".github/readme/oms-architecture.svg" alt="OMS system architecture: oms-ui, API clients and mission-control call oms-core; oms-core writes to PostgreSQL and publishes through the outbox to Kafka; the exchange simulator, the streaming service and the price service around it; Grafana Alloy and the LGTM stack below" width="100%">
</p>

- **Commands and queries are separate APIs** (`/api/command/execute`, `/api/query/**`) over one
  `orders` table (shared-table CQRS). Read-only queries can be served from the replica.
- **One transaction per command** writes `orders`, `order_events` and `outbox`. Nothing publishes
  to Kafka directly from the command path.
- **Contracts first.** OpenAPI specs and Avro schemas live only in `oms-contracts`. Every service
  consumes the generated models.
- **Kafka is the integration backbone**: commands in, orders, executions and order executions out,
  and a dead-letter topic per consumer. Its error policy is one shared library, `oms-kafka-errors`.
- **Every service is observable** through OTLP to Grafana Alloy, labelled by `service_name`.

### Order flow

<p align="center">
  <img src=".github/readme/order-flow.svg" alt="Order flow: a client posts an OrderCreateCmd; oms-core checks, runs the creation pipeline and commits order, event and outbox row in one transaction; the outbox relay publishes to Kafka; the exchange simulator accepts and fills the order through the commands topic; the streaming service pushes each change to the UI blotter" width="100%">
</p>

## Modules

| Module | What it is | Port |
|---|---|---|
| [oms-core](oms-core/) | Command and query service: state machine, task pipelines, event log, outbox, queries | 8090 (8093 as `oms-query`) |
| [oms-streaming-service](oms-streaming-service/) | Kafka → RSocket streaming of orders and fills to the blotter | 8092, RSocket 7000 |
| [oms-exchange-simulator](oms-exchange-simulator/) | A simulated venue: accepts, fills and expires market orders | 8094 |
| [oms-price-service](oms-price-service/) | Prices, instrument list and closes from a market data provider, with a static fallback | 8098 |
| [oms-ui](oms-ui/) | React admin tool: blotters, order entry, outbox and dead-letter operations | 8080 |
| [oms-contracts](oms-contracts/) | The only copy of the OpenAPI specs and Avro schemas, and the models generated from them | library |
| [oms-kafka-errors](oms-kafka-errors/) | The Kafka error policy: classify, retry, dead-letter | library |
| [mission-control](mission-control/) | The test bench for the running stack: load runs with latency charts and AI-assisted investigation, scenarios and injected faults | 8099 |
| [oms-knowledge-base](oms-knowledge-base/) | Specifications, decisions and how-tos, served to AI assistants over MCP | — |

Each module's README describes its architecture, features, configuration and how to run it alone.

## Quick start

**Prerequisites:** Docker with Compose and JDK 25. Node.js 22 is only needed for `mission-control`, the
frontend's own commands and the repository's checks.

```bash
# Build the jars first: the images copy them
./gradlew bootJarAll

# Build the images and start everything: the services, PostgreSQL with a replica, Kafka, Keycloak and the LGTM stack
docker compose up -d --build

# Rebuild and restart one service after a change
(cd oms-core && ./gradlew bootJar)
docker compose up -d --build oms-core
```

Then open:

| What | Where | Sign in |
|---|---|---|
| OMS UI | http://localhost:8080 | `trader-1` / `trader-1`; `ops-1` / `ops-1` for the operations tabs |
| oms-core Swagger UI | http://localhost:8090/swagger-ui.html | a bearer token from Keycloak |
| Grafana | http://localhost:3000 | `admin` / `secret` |
| Keycloak admin | http://localhost:8180 | `admin` / `admin` |
| Kafka Control Center | http://localhost:9021 | — |

These are development defaults. Override them in a root `.env` file, which also holds the market
data provider's key for `oms-price-service`.

**Build and test without Docker**

```bash
./gradlew buildAll      # compile, package and run the unit tests of every module
./gradlew checkAll      # everything, including oms-core's Testcontainers integration tests
cd oms-core && ./gradlew bootRun    # run one service against the compose infrastructure
```

## Observability

Every service pushes traces, metrics and logs over OTLP to **Grafana Alloy**. Alloy forwards them
to **Mimir** (metrics), **Loki** (logs) and **Tempo** (traces). Grafana comes provisioned with:

- the dashboards **OMS Overview**, **OMS Services** and **OMS Pipeline**, with order-flow,
  pipeline, task and outbox metrics;
- alert rules for a stuck outbox, backlog age, dead letters, replica lag, relay leadership, SLA
  latency and more;
- trace-to-log and trace-to-metric links. Below each command's span are spans for its processor,
  its pipeline and each task. Find one flow with `{ span.oms.correlation_id = "<id>" }`.

Details, thresholds and runbooks:
[infrastructure/observability.md](oms-knowledge-base/infrastructure/observability.md).

## Documentation

| Where | What |
|---|---|
| [oms-knowledge-base/](oms-knowledge-base/index.md) | The knowledge base: capabilities and requirements, domain model, framework, architecture decisions, patterns, infrastructure, delivery. Start at `index.md`. |
| [openwiki/](openwiki/index.md) | A generated code wiki, refreshed by a scheduled workflow |
| [specs/](specs/README.md) | Spec tickets: every non-trivial change, from proposal to verification |
| [CLAUDE.md](CLAUDE.md) | Conventions, commands and workflow for contributors and coding agents |
| Module READMEs | Architecture, features and configuration of each service |

The knowledge base is also served to AI assistants over MCP by the
[knowledge-server](https://github.com/tbaderts/knowledge-server), which runs from its own checkout
next to this one.

## Development workflow

- **Spec-driven.** A non-trivial change is a ticket in `specs/` that passes five gated stages:
  proposal, design, plan, implement and verify. Designs are checked against the
  [architecture policies](specs/policies/architecture-policies.md). See
  [specs/README.md](specs/README.md).
- **Contracts before code.** Change the OpenAPI spec or Avro schema in `oms-contracts`, then
  regenerate with `cd oms-contracts && ./gradlew build`. Generated code is never edited.
- **Tests first.** The tests are JUnit 5 and Mockito, and Testcontainers integration tests run
  against real PostgreSQL and Kafka. Each acceptance criterion maps to a test.
- **Documentation follows behaviour.** A change updates its knowledge-base page in the same ticket.
  The pages and READMEs are checked by `node tools/okf-check/okf-check.mjs oms-knowledge-base` and
  `node tools/docs-check/docs-check.mjs`.
- **Commits** follow Conventional Commits, `type(scope): summary`, with the spec ticket named.

**Tech stack:**
- Java 25 and Spring Boot 4.1, with Spring Kafka, Spring Data JPA and Jackson 3
- PostgreSQL 18 and Liquibase
- Kafka with Avro and Schema Registry
- RSocket
- React 19, AG Grid and Vite
- OpenTelemetry with Grafana Alloy, Mimir, Loki and Tempo
- Keycloak

## License

[MIT](LICENSE) © 2026 Toni Badertscher. You may use, copy, modify and distribute the code,
provided the copyright notice and the licence text stay in copies.
