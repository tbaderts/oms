---
aliases: [architecture/c4-model, c4, architecture diagrams]
type: Architecture
title: "C4 Model"
description: "Curated C4 views of the OMS: system context, containers, messaging topology, storage and the order round trip. The authoritative architecture diagrams."
tags: [architecture, c4, system-context, containers, kafka, diagrams]
status: draft
updated: "2026-12-11T12:00:00Z"
generated: { by: claude/claude-opus-5-5, at: "2026-12-01T12:00:00Z" }
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:README.md"
  - resource: "repo:mission-control/README.md"
  - resource: "repo:oms-streaming-service/src/main/resources/application.yml"
  - resource: "repo:oms-ui/src/main/resources/application.yml"
  - resource: "repo:oms-knowledge-base/architecture/context/market-adapter.md"
---
# C4 Model

The OMS drawn with the [C4 model](https://c4model.com): one picture per zoom level, each answering one
question. These diagrams record **intent**: boundaries, ownership and which parts are planned. That
can't be read from the code alone, so they are maintained by hand. Generated docs (`openwiki/`)
link here instead of redrawing them, and add the lower-level views (components, sequences, state
machines) that *can* be read from the code.

| View | Question it answers |
|---|---|
| [1. System context](#1-system-context) | Who uses the OMS and what is it connected to? |
| [2. Containers](#2-containers) | What runs, and how do the parts talk? |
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
  obs["<b>Observability platform</b><br/>Grafana LGTM"]
  ks["<b>Knowledge Server</b><br/>MCP + hybrid search<br/>(knowledge-server repo)"]

  trader -->|"web UI: order entry, blotters"| oms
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
  class av,obs,ks ext
  class venue,booking planned
```

- **Venues are not connected.** The [Exchange Simulator](exchange-simulator.md) plays the venue
  inside the OMS. The planned [Market Adapter](market-adapter.md) will replace it behind the same
  Kafka contract, so going live is a deployment change, not an OMS change.
- **No booking consumer exists yet.** `oms_order_executions` is published for one. Today only
  Mission Control reads it.
- **Alpha Vantage is reached by one service only**, the Price Service, which holds the key and
  enforces the request budget.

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

  av["Alpha Vantage"]
  lgtm["Grafana LGTM<br/>via Alloy (OTLP)"]
  adapter["Market adapter → venues<br/>(planned)"]

  trader -->|HTTPS| ui
  trader -->|"REST: /api/command, /api/query"| core
  trader -->|"RSocket over WebSocket"| stream
  ui -->|"REST, server to server"| price
  price -->|HTTPS| av
  sim -->|"REST: reference prices"| price

  core -->|"JDBC: one transaction<br/>per command"| pg
  pg -->|"logical replication<br/>(publication oms_history, no deletes)"| replica
  query -->|JDBC read-only| replica

  core -->|"outbox relay → oms_orders,<br/>oms_executions, oms_order_executions"| kafka
  kafka -->|commands| core
  kafka -->|oms_orders| sim
  sim -->|"commands: accept, fill,<br/>reject, cancel"| kafka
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
  class av,lgtm ext
  class adapter planned
  style OMS fill:none,stroke:#1168bd,stroke-width:2px,stroke-dasharray:6 3
```

- **oms-core is the only writer.** No other service touches its database. They use its REST APIs
  or the topics it publishes.
- **The browser calls three containers directly**: `oms-ui` (SPA and market data), `oms-core`
  (commands and REST queries) and the streaming service (live blotters). Market data goes through
  the `oms-ui` backend so the provider key never reaches the browser.
- **`oms-query` is the CQRS read side on the archive** (SPEC-0021, [ADR-003](../decisions/ADR-003-shared-table-cqrs.md)).
  It is deployed but nothing calls it yet: the UI and the streaming snapshot still query `oms-core`.
- **Mission Control** (load testing) is left out to keep the picture readable. It sends commands to
  oms-core over REST and follows `oms_orders` and `oms_order_executions`; see section 3.
- **The four Spring services push telemetry** over OTLP to Alloy, which forwards it to Tempo, Mimir
  and Loki ([Observability](../../infrastructure/observability.md)).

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
  disp -->|"one transaction:<br/>all five tables"| primary

  subgraph primary["PostgreSQL primary"]
    direction TB
    orders[("orders<br/>current state")]
    events[("order_events<br/>append-only, versioned")]
    outbox[("outbox")]
    clog[("command log")]
    proj[("projections")]
  end

  outbox -->|OutboxRelay| kafka[("Kafka")]
  primary -->|"logical replication<br/>publication oms_history<br/>(deletes not replicated)"| replica[("archive replica<br/>full history")]
  arch["RetentionJob<br/>(archiving)"] -->|"deletes archived orders"| primary
  replica --> query["oms-query<br/>read-only API"]

  classDef c fill:#438dd5,stroke:#2e6295,color:#fff
  class disp,arch,query c
```

- **Event log plus current state** ([ADR-002](../decisions/ADR-002-event-sourcing.md)): every change
  appends to `order_events` with a per-order version, in the same transaction as the `orders` row.
  State can be replayed from the log.
- **Commands and queries share the tables** ([ADR-003](../decisions/ADR-003-shared-table-cqrs.md)).
  The replica separates reads physically and keeps history after archiving removes it from the
  primary (SPEC-0052, `RetentionJob`).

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

Rejects, cancels and expiry follow the same path with other commands. See
[Order State](../../domain/model/order-state.md) for the state machines and
[Exchange Simulator](exchange-simulator.md) for the venue's side.

## Keeping this page true

- Update it in the same change as any spec that adds a service, a topic, a store or an external
  dependency. These are the facts drawn here.
- Check it against `docker-compose.yml` (containers, ports, dependencies) and each service's
  `application.yml` (topics).
- Lower-level diagrams belong in the generated wiki (`openwiki/`), which is steered by
  `openwiki/INSTRUCTIONS.md`.
