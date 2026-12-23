---
type: architecture
title: System Overview
description: Runtime topology of the OMS. Covers oms-core, the streaming service, exchange simulator, price service, UI and the Keycloak identity provider, the infrastructure they share, and how an authenticated order flows between them over REST, Kafka and RSocket.
tags: [architecture, topology, kafka, rsocket, docker-compose, order-flow, authentication]
sources:
  - id: openwiki-source-b79fbbd921df689b4bbdc82f
    resource: repo://docker-compose.yml
  - id: openwiki-source-f4991365e0db5af567cfa6f4
    resource: repo://oms-core/README.md
  - id: openwiki-source-f75ade6d757a1db684b830ac
    resource: repo://oms-core/src/main/java/org/example/oms/config/CommandListener.java
  - id: openwiki-source-6c1cadce0f1b66a4931d8afd
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java
  - id: openwiki-source-1bc98a204bedc27f27f02214
    resource: repo://oms-core/src/main/java/org/example/oms/service/tree/TreeLock.java
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-54c14dd8084d641f0557db65
    resource: repo://oms-exchange-simulator/README.md
  - id: openwiki-source-dee0ae916468fa8f3abb6614
    resource: repo://oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java
  - id: openwiki-source-343f9dde46a61b70ecf001fe
    resource: repo://oms-exchange-simulator/src/main/java/org/example/simulator/kafka/OrderMessageListener.java
  - id: openwiki-source-cde645e1b3ca03e65aab196c
    resource: repo://oms-exchange-simulator/src/main/resources/application.yml
  - id: openwiki-source-41648b19a75724bf2893eecc
    resource: repo://oms-streaming-service/README.md
  - id: openwiki-source-b15618877503b8f612b512d3
    resource: repo://oms-streaming-service/src/main/resources/application.yml
generated: { by: "claude-code", at: "2026-12-01T19:08:32.613Z" }
verified:
  - by: openwiki/0.5.1
    at: 2026-12-20T07:15:04.563Z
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
| **oms-core** | 8090 | Command API, query API, pre-trade checks, event log, outbox relay to Kafka, end-of-day jobs, archiving, operator redrive |
| **oms-query** | 8093 | The same oms-core image in profile `query`: the read-only query API on the archive replica (SPEC-0021) |
| **oms-streaming-service** | 8092 HTTP, 7000 RSocket/WebSocket | Live blotter streams: a snapshot from oms-core's query API, then Kafka updates, filtered to the subscriber's accounts |
| **oms-exchange-simulator** | 8094 | Simulated venue: consumes market orders, answers with accept/fill/reject/cancel/replace commands |
| **oms-price-service** | 8098 | Only caller of the market data provider (Alpha Vantage); quotes, instruments, end-of-day closes. oms-core, the simulator and oms-ui call it |
| **oms-ui** | 8080 | Serves the React admin SPA, its runtime config, and a market-data proxy to the price service |
| **keycloak** | 8180 | Development identity provider (ADR-007): issues the bearer tokens that oms-core, oms-query and the streaming service validate |

oms-core, oms-query and the streaming service are OAuth2 resource servers (SPEC-0097, SPEC-0105).
All three share one pair of settings in compose: the issuer `http://localhost:8180/realms/oms`, which
every token names, and the JWK set URI `http://keycloak:8180/...`, which the containers use to fetch
the signing keys in-network. See
[Authentication, Roles and Account Entitlements](../security/authentication-and-authorization.md).

Infrastructure from the root `docker-compose.yml` on network `app-net`:

- **Kafka**: Confluent `cp-kafka` broker on 9092, Schema Registry on 8081, Control Center on 9021.
- **Databases**: PostgreSQL primary on 5432 and the `postgres-replica` archive replica on 5433, with
  pgAdmin alongside. `oms-query` reads the replica.
- **Observability**: the LGTM stack. Alloy takes OTLP on 4317/4318, and Grafana runs on 3000 with
  Loki, Mimir and Tempo behind it. Grafana's alert notifications go to the `alert-sink` container by
  default. A Grafana MCP server listens on 127.0.0.1:8096.

See [Local Stack and Configuration](../operations/local-stack-and-configuration.md) and
[Observability](../operations/observability.md).

## End-to-end order flow

```mermaid
sequenceDiagram
  autonumber
  participant UI as oms-ui SPA
  participant KC as Keycloak
  participant Core as oms-core
  participant Px as oms-price-service
  participant DB as PostgreSQL primary
  participant K as Kafka
  participant Sim as oms-exchange-simulator
  participant Str as oms-streaming-service

  UI->>KC: OIDC sign-in, access token (JWT)
  UI->>Core: REST POST /api/command/execute (OrderCreateCmd, Bearer token)
  Core->>Px: REST last price (MARKET orders, before the transaction)
  Core->>DB: JDBC, one tx: checks, orders, order_events, outbox, command_log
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

1. **Create.** The SPA (or any client) posts an `OrderCreateCmd` with a bearer token to oms-core's
   command API. oms-core validates the token, checks that the caller's roles allow that command
   type, and `CommandDispatcher` runs the create pipeline in one transaction. The pipeline applies
   the pre-trade checks (order rules, instrument and account reference data, account limits), then
   writes the order row, appends an `order_events` entry, stages outbox rows and writes the
   command-log row. A MARKET order's reference price is fetched from the price service before the
   transaction begins, so no database connection is held while it answers. See
   [Command Intake and Dispatch](../oms-core/command-processing.md) and
   [Pre-Trade Checks](../oms-core/pre-trade-checks.md).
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
places **market orders** from it with `OrderPlaceCmd`, and their fills, rejects and cancels ripple up
to the client order in the same transaction. See [Order Trees](../oms-core/order-trees.md).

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
- **One writer per order tree.** A command that changes an order locks the root of its tree first,
  then the order, so writes to one tree are serialised and different trees run in parallel.
- **Contracts in one place.** OpenAPI specs and Avro schemas live in `oms-contracts`. See
  [Build and Shared Contracts](build-and-contracts.md).
- **One Kafka error policy.** Every consumer and producer retries with the same back-off and
  dead-letters to `<topic>.<service>.DLT`. The policy classes live once, in the `oms-kafka-errors`
  library. See
  [Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md).
- **Authenticated by default.** Every `/api/**` call to oms-core needs a valid JWT. Operator
  endpoints and most actuator endpoints need the role `oms-ops`, each command type has its own
  required roles, and queries and streams return only the accounts the caller is entitled to. See
  [Authentication, Roles and Account Entitlements](../security/authentication-and-authorization.md).
- **Fail-closed pre-trade checks.** A new order is refused when its instrument or account is
  unknown, a limit would be exceeded, or a MARKET order cannot be valued because the price service
  does not answer. See [Pre-Trade Checks](../oms-core/pre-trade-checks.md).
- **Operator recovery.** Parked outbox rows and dead-lettered commands can be sent again through the
  redrive endpoints. See [Redrive](../operations/redrive-and-recovery.md).
- **Kafka is optional for oms-core.** With `KAFKA_ENABLED=false` (the host-native default), it still
  records events and stages outbox rows, but no relay or listener runs.

## Further reading

The project's own knowledge base, `oms-knowledge-base/`, holds the domain model, ADRs and
requirements. Start at `oms-knowledge-base/index.md`. How changes are proposed and verified is in
[Spec-Driven Development Workflow](../workflows/spec-driven-development.md).
