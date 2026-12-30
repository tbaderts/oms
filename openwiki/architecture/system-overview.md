---
type: architecture
title: System Overview
description: Runtime topology of the OMS. Covers oms-core, the streaming service, exchange simulator, price service and UI, the identity provider and infrastructure they share, and how an order flows between them over REST, Kafka and RSocket.
tags: [architecture, topology, kafka, rsocket, docker-compose, order-flow]
sources:
  - id: openwiki-source-a2371d6362e5db4bc834ad03
    resource: repo://CLAUDE.md
  - id: openwiki-source-b79fbbd921df689b4bbdc82f
    resource: repo://docker-compose.yml
  - id: openwiki-source-f4991365e0db5af567cfa6f4
    resource: repo://oms-core/README.md
  - id: openwiki-source-da9155150b360d9080bf9380
    resource: repo://oms-core/src/main/java/org/omslab/core/config/CommandListener.java
  - id: openwiki-source-7fbbf8d703cc1c0b13fa4293
    resource: repo://oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java
  - id: openwiki-source-c235e27c86cfd836e2d81d85
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/CommandDispatcher.java
  - id: openwiki-source-885445c340bae7408a9987f1
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/HeldKeys.java
  - id: openwiki-source-9b34b954f9c01adf9d215554
    resource: repo://oms-core/src/main/java/org/omslab/core/service/tree/TreeLock.java
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-54c14dd8084d641f0557db65
    resource: repo://oms-exchange-simulator/README.md
  - id: openwiki-source-0503bbf4f4801c811d909df4
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/ExchangeEngine.java
  - id: openwiki-source-350c93f9314305377eb3440b
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/OrderMessageListener.java
  - id: openwiki-source-cde645e1b3ca03e65aab196c
    resource: repo://oms-exchange-simulator/src/main/resources/application.yml
  - id: openwiki-source-8e82fdc5ffb30680c09ee332
    resource: repo://oms-knowledge-base/architecture/context/c4-model.md
  - id: openwiki-source-8ca78e5d4d9c6d1486ac7479
    resource: repo://oms-knowledge-base/index.md
  - id: openwiki-source-41648b19a75724bf2893eecc
    resource: repo://oms-streaming-service/README.md
  - id: openwiki-source-b15618877503b8f612b512d3
    resource: repo://oms-streaming-service/src/main/resources/application.yml
  - id: openwiki-source-23775c3de52f3ab95a13cb8b
    resource: repo://README.md
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
---

# System Overview

The OMS is a set of Spring Boot services around one write-side service, **oms-core**. oms-core owns
all order and execution state in PostgreSQL. The other services reach that state through oms-core's
REST APIs or the Kafka topics it publishes. They never touch its database.

**System context and containers** are drawn by hand in the knowledge base's
[C4 Model](../../oms-knowledge-base/architecture/context/c4-model.md) and are not repeated here. This
page and the rest of the wiki cover the levels below: how the containers cooperate on an order, and
what happens inside them. The component view of oms-core is in
[oms-core Components](../oms-core/components.md).

## Services

| Service | Port(s) | Role |
|---|---|---|
| **oms-core** | 8090 | Command API, query API, event log, outbox relay to Kafka, end-of-day jobs, archiving |
| **oms-query** | 8093 | The same oms-core image in profile `query`: the read-only query API on the archive replica (SPEC-0021) |
| **oms-streaming-service** | 8092 HTTP, 7000 RSocket/WebSocket | Live blotter streams: a snapshot from oms-core's query API, then Kafka updates. Several instances may run on one Kafka (SPEC-0176) |
| **oms-exchange-simulator** | 8094 | Simulated venue: consumes market orders, answers with accept/fill/reject/cancel/replace commands |
| **oms-price-service** | 8098 | Only caller of the market data provider (Alpha Vantage); quotes, instruments, end-of-day closes |
| **oms-ui** | 8080 | Serves the React admin SPA, its runtime config, and a market-data proxy to the price service |

Infrastructure from the root `docker-compose.yml` on network `app-net`:

- **Identity**: Keycloak on 8180, realm `oms`. The UI signs in there, and oms-core, `oms-query` and
  the streaming service check its tokens (SPEC-0097).
- **Kafka**: Confluent `cp-kafka` broker on 9092, Schema Registry on 8081, Control Center on 9021,
  and `kafka-exporter` for the broker's metrics.
- **Databases**: PostgreSQL primary on 5432 and the `postgres-replica` archive replica on 5433, with
  pgAdmin alongside. `oms-query` reads the replica.
- **Observability**: the LGTM stack. Alloy takes OTLP on 4317/4318, and Grafana runs on 3000 with
  Loki, Mimir and Tempo behind it. Alerts go to `alert-sink` unless a webhook is set (SPEC-0100). A
  Grafana MCP server listens on 127.0.0.1:8096.

A second oms-core (`oms-core-2`, port 8095) starts only with the compose profile `two-instances`
(SPEC-0144).

See [Local Stack and Configuration](../operations/local-stack-and-configuration.md) and
[Observability](../operations/observability.md).

## End-to-end order flow

```mermaid
sequenceDiagram
  autonumber
  participant UI as oms-ui SPA
  participant Core as oms-core
  participant DB as PostgreSQL primary
  participant K as Kafka
  participant Sim as oms-exchange-simulator
  participant Str as oms-streaming-service

  UI->>Core: REST POST /api/command/execute (OrderCreateCmd, bearer token)
  Note over Core: role check, order rules, pre-trade limits
  Core->>DB: JDBC, one tx: orders, order_events, outbox, command_log
  Core-->>UI: 201 CommandResult (id, eventVersion)
  Core->>K: OutboxRelay: oms_orders / OrderMessage (Avro)
  K->>Sim: oms_orders / OrderMessage (leg MKT, state UNACK)
  Sim->>K: commands / OrderAcceptCmd, then ExecutionCreateCmd
  K->>Core: CommandListener consumes commands
  Core->>DB: JDBC, one tx per command: order, execution, events, outbox
  Core->>K: oms_orders, oms_executions, oms_order_executions
  K->>Str: oms_orders / oms_executions
  Str-->>UI: RSocket over WebSocket: blotter updates
```

The REST call returns as soon as the create commits. Everything after that is asynchronous and goes
through Kafka, so the venue's answers reach oms-core on the same path as any other command.

1. **Create.** The SPA (or any client) posts an `OrderCreateCmd` to oms-core's command API with its
   bearer token. The caller needs a role that may send the command
   ([Security](../oms-core/security-and-entitlements.md)), and the order must pass the order rules
   and the account's limits ([Validation and Limits](../oms-core/validation-limits-and-calendar.md)).
   `CommandDispatcher` runs the create pipeline in one transaction. That transaction writes the order
   row, appends an `order_events` entry, stages outbox rows and writes the command-log row. See
   [Command Intake and Dispatch](../oms-core/command-processing.md).
2. **Publish.** `OutboxRelay` drains the outbox to Kafka. Order state goes to `oms_orders` as
   `OrderMessage`, venue fills go to `oms_executions`, and fills joined with their order go to
   `oms_order_executions`. See [Transactional Outbox](../oms-core/outbox-and-kafka-publishing.md).
3. **Venue.** The exchange simulator consumes `oms_orders` and works market orders (leg `MKT`)
   only. It prices each order against reference prices from the price service, then answers on the
   `commands` topic with FIX-style responses: an acknowledgement becomes `OrderAcceptCmd`, a trade
   becomes `ExecutionCreateCmd`, and rejects, cancels and replaces become their own commands. See
   [Exchange Simulator](../services/exchange-simulator.md).
4. **Apply.** oms-core's Kafka `CommandListener` consumes `commands` and dispatches each one through
   the same `CommandDispatcher` as REST. Fills update quantities, average price and order state.
   See [Order Lifecycle and Execution Processing](../oms-core/order-and-execution-flows.md).
5. **View.** The streaming service sends the browser a snapshot from oms-core's query API, then
   streams the matching `oms_orders` and `oms_executions` events over RSocket. In REST mode the UI
   queries oms-core directly. See [Streaming Service](../services/streaming-service.md) and
   [OMS UI](../services/oms-ui.md).

A desk-worked order adds one level. A **client order** (leg `CLI`) never goes to the venue. The desk
places **market orders** from it with `OrderPlaceCmd`, never at a price worse than the client's limit
(SPEC-0178), and their fills, rejects and cancels ripple up to the client order in the same
transaction. See [Order Trees](../oms-core/order-trees.md).

## Planned extensions

Two parts of the topology are designed but not built. Each reuses an existing Kafka contract, so
going live is a deployment change, not an OMS change. The full producer-and-consumer view is in the
[C4 Model](../../oms-knowledge-base/architecture/context/c4-model.md#3-messaging-topology); the
diagram below marks the planned parts with the C4 `planned` class and dashed edges.

```mermaid
flowchart LR
  core["oms-core"]
  sim["exchange-simulator (built)"]
  adapter["market adapter (planned)"]
  booking["booking consumer (planned)"]
  tOrders[("oms_orders")]
  tCmd[("commands")]
  tOexec[("oms_order_executions")]

  core -->|"outbox relay"| tOrders
  tOrders --> sim
  sim -->|"accept, fill, reject, cancel, replace"| tCmd
  tCmd --> core
  core -->|"outbox relay"| tOexec
  tOrders -.->|"same contract"| adapter
  adapter -.->|"commands"| tCmd
  tOexec -.-> booking

  classDef svc fill:#438dd5,stroke:#2e6295,color:#fff
  classDef topic fill:#f5a623,stroke:#b87a14,color:#000
  classDef planned fill:#8a8a8a,stroke:#6b6b6b,color:#fff,stroke-dasharray:5 5
  class core,sim svc
  class tOrders,tCmd,tOexec topic
  class adapter,booking planned
```

The **market adapter** will replace the exchange simulator behind the same `oms_orders` /
`commands` contract, routing market orders to real venues over FIX. A **booking consumer** will
read `oms_order_executions` (fills joined with their order, SPEC-0019) into the back office; today
only Mission Control reads that topic.

## Architectural properties

- **Event log with current state.** Every change appends to `order_events` with a per-order
  `version`, in the same transaction as the `orders` row. Commands and queries have separate APIs
  and models, but they read the same tables. The read-only `oms-query` service serves the same query
  API from the archive replica, which also keeps archived orders. See
  [Event Log, Versioning and Replay](../oms-core/event-log-and-versioning.md) and
  [Query API and Projections](../oms-core/query-api-and-projections.md).
- **No direct publishing.** Kafka publication goes through the transactional outbox, so a committed
  change is never lost and a rolled-back change is never published.
- **One command path.** REST, Kafka and the scheduled jobs (expiry, end of day) all dispatch through
  `CommandDispatcher`. Every command gets a command-log row and the same duplicate detection.
- **A dead letter holds its order tree.** After a command is dead-lettered, later commands for the
  same tree are not applied until an operator has redriven it (SPEC-0149), so nothing overtakes it.
- **One writer per order tree.** A command that changes an order locks the root of its tree first,
  then the order, so writes to one tree are serialised and different trees run in parallel.
- **Contracts in one place.** OpenAPI specs and Avro schemas live in `oms-contracts`. See
  [Build and Shared Contracts](build-and-contracts.md).
- **One Kafka error policy.** Every consumer and producer retries with the same back-off and
  dead-letters to `<topic>.<service>.DLT`. The policy is one library, `oms-kafka-errors` (SPEC-0107).
  See
  [Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md).
- **Kafka is optional for oms-core.** With `KAFKA_ENABLED=false` (the host-native default), it still
  records events and stages outbox rows, but no relay or listener runs.

## Further reading

The project's own knowledge base, `oms-knowledge-base/`, holds the domain model, ADRs and
requirements. Start at `oms-knowledge-base/index.md`. How changes are proposed and verified is in
[Spec-Driven Development Workflow](../workflows/spec-driven-development.md).
