---
aliases: [architecture/c4-model, architecture/context/system-context, architecture/system-context, c4, architecture diagrams, system context]
type: Architecture
title: "C4 Model"
description: "The architecture diagrams of the OMS: system context, containers with ports, the component list, Kafka topics with producers and consumers, storage and replication, and the round trip of an order."
tags: [architecture, c4, system-context, containers, components, kafka, diagrams]
status: stable
updated: "2026-12-29T08:22:54Z"
generated: { by: claude/claude-opus-5-5, at: "2026-12-01T12:00:00Z" }
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:settings.gradle"
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/017-partition-order-events.yaml"
  - resource: "repo:oms-streaming-service/src/main/resources/application.yml"
  - resource: "repo:oms-ui/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryServiceReplicaIntegrationTest.java"
relations:
  decidedBy: [ADR-001, ADR-002, ADR-003, ADR-004, ADR-005, ADR-006, ADR-007, ADR-008]
---
# C4 Model

The OMS drawn with the [C4 model](https://c4model.com), one picture per zoom level, and the list of its
components. The diagrams are kept by hand, because boundaries, ownership and planned parts cannot be
read from the code alone. The generated code wiki (`openwiki/`) links here and adds the lower-level
views.

| View | Question it answers |
|---|---|
| [1. System context](#1-system-context) | Who uses the OMS and what is it connected to? |
| [2. Containers](#2-containers) | What runs, and how do the parts talk? |
| [Components](#components) | What is each part for, and where is its page? |
| [3. Messaging topology](#3-messaging-topology) | Who produces and consumes each Kafka topic? |
| [4. Storage](#4-storage) | Where does state live, and how does it reach the archive? |
| [5. Order round trip](#5-order-round-trip) | What happens, in order, when an order is placed? |

**Legend.** Dark blue = person · blue = OMS · light blue = OMS container · grey = external system ·
dashed = planned, not built.

## 1. System context

```mermaid
flowchart TB
  trader(["<b>Trader / Operations</b><br/>enters, watches and<br/>manages orders"])
  dev(["<b>Developer / AI assistant</b><br/>builds and investigates<br/>the OMS"])

  oms["<b>Order Management System</b><br/>Captures orders, routes market orders to venues,<br/>applies executions, keeps the full order history"]

  venue["<b>Trading venues</b><br/>exchanges and brokers (FIX)"]
  av["<b>Alpha Vantage</b><br/>market data provider"]
  booking["<b>Booking / back office</b><br/>settlement, positions"]
  idp["<b>Identity provider</b><br/>OpenID Connect<br/>(Keycloak in development)"]
  obs["<b>Observability platform</b><br/>Grafana LGTM"]
  ks["<b>Knowledge Server</b><br/>MCP + hybrid search<br/>(knowledge-server repo)"]

  trader -->|"web UI: order entry, blotters"| oms
  trader -->|signs in| idp
  oms -->|"validates tokens with its keys"| idp
  oms -.->|"orders via market adapter, FIX<br/>(planned; simulated today)"| venue
  venue -.->|execution reports| oms
  oms -->|"quotes, instrument search<br/>(request budget)"| av
  oms -.->|"executions joined with orders<br/>(oms_order_executions)"| booking
  oms -->|"traces, metrics, logs (OTLP)"| obs
  dev -->|MCP| ks
  ks -->|"reads oms-knowledge-base/, openwiki/"| oms
  dev -->|"dashboards, Grafana MCP"| obs

  classDef person fill:#08427b,stroke:#052e56,color:#fff
  classDef system fill:#1168bd,stroke:#0b4884,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
  classDef planned fill:#8a8a8a,stroke:#6b6b6b,color:#fff,stroke-dasharray:5 5
  class trader,dev person
  class oms system
  class av,obs,ks,idp ext
  class venue,booking planned
```

- **Venues are not connected.** The [Exchange Simulator](exchange-simulator.md) plays the venue
  inside the OMS. The planned [Market Adapter](market-adapter.md) will replace it behind the same
  Kafka contract, so going live is a deployment change, not an OMS change.
- **No booking consumer exists yet.** `oms_order_executions` is published for one. Today only
  Mission Control reads it.
- **Alpha Vantage is reached by one service only**, the Price Service, which holds the key and
  enforces the request budget.
- **The identity provider is replaceable.** The services know only its issuer, its keys and the
  audience ([ADR-007](../decisions/ADR-007-development-identity-provider.md)).

## 2. Containers

```mermaid
flowchart LR
  trader(["Trader / Operations"])

  subgraph OMS["Order Management System"]
    direction LR
    ui["<b>oms-ui</b><br/>Spring Boot + React SPA<br/>:8080<br/>serves SPA, market-data proxy"]
    core["<b>oms-core</b><br/>Spring Boot<br/>:8090<br/>commands, state, event log,<br/>outbox, query API, EOD jobs"]
    query["<b>oms-query</b><br/>oms-core, profile query<br/>:8093<br/>read-only query API on the archive"]
    stream["<b>oms-streaming-service</b><br/>Spring Boot<br/>:7000 RSocket, :8092 HTTP<br/>filtered live blotters"]
    sim["<b>oms-exchange-simulator</b><br/>Spring Boot<br/>:8094<br/>plays the venue"]
    price["<b>oms-price-service</b><br/>Spring Boot<br/>:8098<br/>quotes, instruments, EOD closes"]
    kafka[("<b>Kafka</b><br/>+ Schema Registry (Avro)")]
    pg[("<b>PostgreSQL</b><br/>primary :5432")]
    replica[("<b>PostgreSQL</b><br/>archive replica :5433")]
  end

  idp["<b>Keycloak</b><br/>:8180<br/>identity provider"]
  av["Alpha Vantage"]
  lgtm["Grafana LGTM<br/>via Alloy (OTLP)"]
  adapter["Market adapter → venues<br/>(planned)"]

  trader -->|HTTPS| ui
  trader -->|"REST: /api/command, /api/query"| core
  trader -->|"RSocket over WebSocket"| stream
  ui -->|"REST, server to server"| price
  price -->|HTTPS| av
  sim -->|"REST: reference prices"| price
  core -->|"REST: price of a MARKET order<br/>for the pre-trade limits,<br/>instrument listing"| price
  trader -->|sign-in| idp
  core & query & stream -.->|"token keys"| idp

  core -->|"JDBC: one transaction<br/>per command"| pg
  pg -->|"logical replication<br/>(publication oms_history, no deletes)"| replica
  query -->|JDBC read-only| replica

  core -->|"outbox relay → oms_orders,<br/>oms_executions, oms_order_executions"| kafka
  kafka -->|commands| core
  kafka -->|oms_orders| sim
  sim -->|"commands: accept, fill,<br/>reject, cancel, replace"| kafka
  kafka -->|"oms_orders, oms_executions"| stream
  stream -->|"REST: snapshot"| core

  kafka -.-|"same contract as the simulator"| adapter
  OMS -.->|OTLP| lgtm

  classDef person fill:#08427b,stroke:#052e56,color:#fff
  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef store fill:#438dd5,stroke:#2e6295,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
  classDef planned fill:#8a8a8a,stroke:#6b6b6b,color:#fff,stroke-dasharray:5 5
  class trader person
  class ui,core,query,stream,sim,price container
  class kafka,pg,replica store
  class av,lgtm,idp ext
  class adapter planned
  style OMS fill:none,stroke:#1168bd,stroke-width:2px,stroke-dasharray:6 3
```

- **oms-core is the only writer.** No other service touches its database. They use its REST APIs
  or the topics it publishes.
- **The browser calls three containers directly**: `oms-ui` (the web app and market data), `oms-core`
  (commands and queries) and the streaming service (live blotters). Market data goes through the
  `oms-ui` backend, so the provider key never reaches the browser.
- **The browser signs in at Keycloak** and sends the bearer token to oms-core and the streaming
  service. The streaming service reads each snapshot from oms-core with the subscriber's token.
- **`oms-query` is the oms-core image started with the profile `query`.** It reads only the archive
  replica ([ADR-003](../decisions/ADR-003-shared-table-cqrs.md)). Nothing in the stack calls it: the
  UI and the streaming snapshot query `oms-core`.
- **A second oms-core** (`oms-core-2`, :8095) starts only with the compose profile `two-instances`.
- **All Spring services push telemetry** over OTLP to Alloy
  ([Observability](../../infrastructure/observability.md)).
- Ports, start commands and the supporting containers (Control Center, pgAdmin, kafka-exporter,
  alert-sink, Grafana MCP) are in [Local Docker Stack](../../infrastructure/local-docker-stack.md).

## Components

Every part of the OMS and the tools around it, with its page.

| Component | Role |
|---|---|
| [oms-core](oms-core.md) | Commands, order state, event log, outbox, queries; also runs as the read-only `oms-query` |
| [Streaming Service](streaming-service.md) | Live orders and executions for the UI over RSocket |
| [Exchange Simulator](exchange-simulator.md) | Plays the venue |
| [Price Service](price-service.md) | Instrument search, quotes within a request budget, end-of-day closes |
| [OMS UI](oms-ui.md) | Admin tool, order entry and trade blotter |
| [oms-contracts](oms-contracts.md) | The OpenAPI and Avro contracts and the models generated from them |
| `oms-kafka-errors` | Library with the [Kafka error policy](../patterns/kafka-messaging.md#error-policy-every-consumer-and-producer) |
| [Market Adapter](market-adapter.md) | Planned: the connection to real venues |
| [Mission Control](../../tools/mission-control.md) | Load runs and latency investigation: sends commands over REST, follows `oms_orders` and `oms_order_executions` |
| [Developer Cockpit](../../tools/developer-cockpit.md) | Desktop tool for the spec workflow, the stack and the knowledge base; own repository |
| [Knowledge Server](../../tools/knowledge-server.md) | Search over this knowledge base for AI assistants (MCP, :8091); own repository |
| [KB Explorer](../../tools/kb-explorer.md) | Web view of this knowledge base (:8097); part of the knowledge-server repository |

## 3. Messaging topology

```mermaid
flowchart LR
  core["oms-core"]
  sim["exchange-simulator"]
  adapter["market adapter (planned)"]
  stream["streaming-service"]
  mc["Mission Control"]
  booking["booking (planned)"]

  t_orders[["oms_orders<br/>OrderMessage"]]
  t_exec[["oms_executions<br/>fills as the venue reported them"]]
  t_oexec[["oms_order_executions<br/>fill + order, for booking"]]
  t_cmd[["commands<br/>OrderAcceptCmd, ExecutionCreateCmd, …"]]
  t_dlt[["&lt;topic&gt;.&lt;service&gt;.DLT<br/>dead letters"]]

  core -->|outbox relay| t_orders
  core -->|outbox relay| t_exec
  core -->|outbox relay| t_oexec
  t_cmd --> core

  t_orders --> sim
  sim --> t_cmd
  t_orders -.-> adapter
  adapter -.-> t_cmd

  t_orders --> stream
  t_exec --> stream
  t_orders --> mc
  t_oexec --> mc
  t_oexec -.-> booking

  core & sim & stream -.->|after retries| t_dlt

  classDef svc fill:#438dd5,stroke:#2e6295,color:#fff
  classDef topic fill:#f5a623,stroke:#b87a14,color:#000
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
  classDef planned fill:#8a8a8a,stroke:#6b6b6b,color:#fff,stroke-dasharray:5 5
  class core,sim,stream svc
  class t_orders,t_exec,t_oexec,t_cmd,t_dlt topic
  class mc ext
  class adapter,booking planned
```

- **Everything oms-core publishes goes through the transactional outbox**
  ([ADR-005](../decisions/ADR-005-transactional-outbox.md)). A committed change is never lost, and a
  rolled-back one is never published.
- **`commands` is the only way in over Kafka.** It is dispatched by the same `CommandDispatcher` as
  REST, with the same command log and duplicate detection. Between the entry points and the
  processors sits the `CommandRegistry`: one entry per command type, naming its Avro mapping and its
  processor ([Kafka Messaging](../patterns/kafka-messaging.md#adding-a-command-type)).
- All payloads are Avro, with schemas in `oms-contracts` and the Schema Registry.

## 4. Storage

```mermaid
flowchart LR
  cmd(["command<br/>(REST or Kafka)"]) --> disp["CommandDispatcher<br/>task pipeline + state machine"]
  disp -->|"one transaction<br/>per command"| primary

  subgraph primary["PostgreSQL primary"]
    direction TB
    orders[("orders<br/>current state")]
    events[("order_events<br/>append-only, versioned")]
    exec[("executions")]
    outbox[("outbox")]
    clog[("command_log")]
    proj[("order_execution_projection")]
  end

  outbox -->|OutboxRelay| kafka[("Kafka")]
  primary -->|"logical replication<br/>publication oms_history<br/>(inserts and updates only)"| replica[("archive replica<br/>full history")]
  arch["RetentionJob<br/>(archiving)"] -->|"deletes archived orders"| primary
  replica --> query["oms-query<br/>read-only API"]

  classDef c fill:#438dd5,stroke:#2e6295,color:#fff
  class disp,arch,query c
```

- **Event log plus current state** ([ADR-002](../decisions/ADR-002-event-sourcing.md)): every change
  appends to `order_events` with a per-order version, in the same transaction as the `orders` row.
  State can be replayed from the log.
- **One transaction per command** writes the order, its event, the fill if there is one, the
  projection, the outbox rows and the command-log row. The log row of a refused command is written in a
  transaction of its own, because the command's transaction rolls back.
- **Commands and queries share the tables** ([ADR-003](../decisions/ADR-003-shared-table-cqrs.md)).
  The replica keeps the full history after the `RetentionJob` has deleted closed orders from the
  primary ([Retention and Archive](../concepts/retention-and-archive.md)).
- **Replicated:** `orders`, `order_events`, `order_event_keys`, `executions`, `command_log`,
  `order_execution_projection`, `replication_heartbeat` and the instruments (`symbol`, `name`, `active`).
- **Not replicated:** the outbox, the reference tables `account` and `account_limit`,
  and `held_command_keys`, which a dead-lettered command fills to stop later commands of the same
  order tree. All tables are described in [State Store](../concepts/state-store.md).

## 5. Order round trip

A dynamic view of the main flow: a market order is entered, acknowledged and filled.

```mermaid
sequenceDiagram
  autonumber
  actor T as Trader
  participant UI as oms-ui (browser)
  participant C as oms-core
  participant DB as PostgreSQL
  participant K as Kafka
  participant S as exchange-simulator
  participant P as price-service
  participant ST as streaming-service

  UI->>ST: subscribe blotter (RSocket)
  ST->>C: snapshot (query API)
  T->>UI: enter order
  UI->>C: POST /api/command/execute (OrderCreateCmd)
  C->>P: reference price for the pre-trade limits
  C->>DB: orders + order_events + outbox (one tx)
  C-->>UI: 201 Created
  C->>K: OrderMessage UNACK → oms_orders (outbox relay)
  K->>ST: OrderMessage
  ST-->>UI: blotter update
  K->>S: OrderMessage (leg MKT)
  S->>P: reference price
  S->>K: OrderAcceptCmd → commands
  K->>C: OrderAcceptCmd
  C->>DB: state LIVE (one tx)
  C->>K: OrderMessage LIVE
  S->>K: ExecutionCreateCmd → commands
  K->>C: ExecutionCreateCmd
  C->>DB: execution, quantities, state FILLED (one tx)
  C->>K: oms_orders, oms_executions, oms_order_executions
  K->>ST: OrderMessage, execution
  ST-->>UI: blotter update
```

Rejects, cancels and replaces follow the same path with other commands. Expiry and close start inside
oms-core ([Order Expiry and Close](../../capabilities/order-expiry-and-close.md)). See
[Order State](../../domain/model/order-state.md) for the state machines and
[Exchange Simulator](exchange-simulator.md) for the venue's side.

## Decisions behind this architecture

- [ADR-001](../decisions/ADR-001-contracts-module.md): one contracts module
- [ADR-002](../decisions/ADR-002-event-sourcing.md): event log with snapshots
- [ADR-003](../decisions/ADR-003-shared-table-cqrs.md): commands and queries on shared tables
- [ADR-004](../decisions/ADR-004-task-pipeline-and-state-machine.md): task pipelines and state machines
- [ADR-005](../decisions/ADR-005-transactional-outbox.md): transactional outbox
- [ADR-006](../decisions/ADR-006-local-kubernetes-platform.md): local Kubernetes for scaling tests
- [ADR-007](../decisions/ADR-007-development-identity-provider.md): identity provider
- [ADR-008](../decisions/ADR-008-no-event-sourcing-framework.md): no event-sourcing framework

## Keeping the diagrams true

- Update this page in the change that adds a service, a topic, a store or an external dependency.
- Check it against `docker-compose.yml` (containers, ports, dependencies) and each service's
  `application.yml` (topics).
