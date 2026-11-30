# Proposal — SPEC-0021: Run a read-only query service on a replica

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Reads and writes share one oms-core instance and one database (ADR-003). Every blotter refresh,
order search and event-log read runs against the tables that the command path locks and appends
to. The architecture review of 2026-10-30 (findings 10 and 11, roadmap ticket D) and the target
architecture (§7.1) call for query instances: the same application in a read-only profile, against
a logical replica.

**What exists today.**
- **The replica.** SPEC-0052 delivered `postgres-replica`, a logical replica that doesn't replicate
  deletes, so it holds the full history, including orders archived from the primary.
  - Nothing serves it. Since SPEC-0052, an order archived after 30 days is gone from every OMS API.
    `retention-and-archive.md` says SPEC-0021's query service is to read it.
- **Most of the query contract.** Event history by order (SPEC-0035), the command log (SPEC-0074)
  and executions by order (SPEC-0020, SPEC-0070) are in `oms-query-api.yml`. Two reads are still
  missing:
  - **One order by id.** It is served only by the hidden `OrderController` (`/api/orders/**`,
    `@Hidden`), outside the contract.
  - **The tree by root.** Only `/search` with a `rootOrderId` filter, which omits the root itself:
    a root order's own `rootOrderId` is null.
- **No read-only profile (finding 11).** An oms-core started against the replica today would:
  - run Liquibase on it;
  - consume commands from Kafka and drain the outbox;
  - try to take leadership and run the scheduled jobs (end of day, partitions, retention,
    reconciliation);
  - serve the command endpoints.

  Each of these would either fail on a read-only database or write where it must not.

**Cost of doing nothing.** CQRS read separation stays a document, archived history stays
unreachable through the OMS, and the replica only serves archiving's verification.

## What Changes

- **A `query` runtime profile in oms-core.** With `SPRING_PROFILES_ACTIVE=query` the instance:
  - consumes no Kafka topic, drains no outbox, and provisions no topics;
  - runs no Liquibase migration;
  - takes no leadership role and runs no scheduled job (end of day, GTD expiry, partition
    maintenance, retention, reconciliation, replica schema set-up);
  - serves no command endpoint (`/api/command/**` is 404), no operations endpoint that reads the
    outbox or Kafka (`/api/query/admin/**` is 404), and no projection rebuild;
  - uses a read-only datasource: every connection is read-only, so any write fails in the database;
  - serves the whole `/api/query/**` contract otherwise, unchanged;
  - reports **replication lag** in `/actuator/health`, and goes `DOWN` above a configured maximum;
  - reports telemetry as `service_name="oms-query"`.
- **A query service in `docker-compose.yml`.** A second oms-core container, `oms-query`, with the
  `query` profile against `postgres-replica`, on port **8093**.
  - It starts after oms-core, which migrates the replica's schema (SPEC-0052).
  - Its health check uses `/actuator/health`.
- **The query contract is complete.** Two operations are added to `oms-query-api.yml` (additive, tag
  `Orders`):
  - `GET /api/query/orders/{orderId}`: one order as `OrderDto`, 404 when unknown;
  - `GET /api/query/orders/{orderId}/tree`: the root order and every order whose `rootOrderId` is
    it, as a flat list of `OrderDto`. The client builds the hierarchy from `parentOrderId`. 404 when
    the root is unknown.
- **BREAKING (undocumented endpoint only).** The hidden `OrderController` (`/api/orders`,
  `/api/orders/{id}`, `/api/orders/orderId/{orderId}`) is removed. It was never in the contract
  (`@Hidden`).
  - Its only consumer is oms-core's own `LoadSuiteRunnerTest`, which moves to
    `GET /api/query/orders/{orderId}`.
  - No other module, script or UI calls it.
- **Archived orders become readable again** through the query service: it reads the replica, which
  keeps them.
- **Documentation.** The knowledge base describes the query profile, the query service, how lag is
  reported and how a client reads its own writes (`eventVersion`).
  - It also corrects the pages that call the query service planned.

## Scope

### In scope

- The `query` profile and everything it switches off, the read-only datasource, the replication-lag
  health indicator and its threshold.
- The `oms-query` compose service.
- The two new query operations, their implementation, and removing `OrderController`.
- Tests for each acceptance criterion, and the knowledge-base updates.

### Out of scope

- **Routing consumers to the query service.**
  - oms-ui, oms-streaming-service and the load tools keep calling oms-core on 8090. Moving them is
    a separate decision: they would then see replication lag, and the UI's command path needs
    oms-core anyway.
  - The query service is reachable on 8093 for anyone who wants it.
- **A gateway or load balancer** in front of several query instances, and **scaling** them.
- **Read-your-writes enforcement on the server.** Clients compare `eventVersion`, as the target
  architecture describes. No blocking wait or version parameter.
- **New filters on existing operations**, such as a `version` filter on the event log, which the
  target architecture lists.
- **Partition maintenance on the replica.** Replicated events after the migration stay in its
  default partition (SPEC-0052 D4). Correct, only less efficient.
- **The metamodel endpoint** (`/api/v1/metamodel`). It describes UI columns, not orders, and reads no
  database. It stays as it is, in both profiles.
- **Views over the replica** (the November review, section 5) and tier-2 projections.
- **Replica high availability or failover.**

## Acceptance Criteria

Tests run oms-core in the `query` profile against a PostgreSQL that holds the OMS schema, or against
a primary and a subscribed replica where replication is the point.

- **AC-1** — Given oms-core started with the `query` profile and Kafka brokers unreachable, when the
  application context starts, then:
  - it starts without error;
  - no Kafka listener container, outbox relay, topic provisioner or dead-letter publisher bean
    exists, and no scheduled job runs;
  - no Liquibase migration runs: the `databasechangelog` table is unchanged;
  - `/actuator/health/leadership` shows that the instance holds no role;
  - no session-level advisory lock is held by it in the database.
- **AC-2** — Given the `query` profile, when a client calls the command API, then:
  - `POST /api/command/execute`, with a valid order create command, is answered 404;
  - no row is added to `orders`, `order_events` or `command_log`;
  - `GET /api/query/admin/outbox/summary` and `GET /api/query/admin/dead-letters` are answered 404.
- **AC-3** — Given the `query` profile, when any statement that writes (`INSERT`, `UPDATE`,
  `DELETE`, DDL) is run through the application's datasource, then the database rejects it as a
  read-only transaction (SQLSTATE `25006`), and the row counts are unchanged.
- **AC-4** — Given the `query` profile against a database holding orders, events, command-log rows
  and executions, when each `/api/query/**` operation of the contract is called (search, executions,
  executions search, events by order, commands by order, the order, the tree), then:
  - each answers 200 with the same body as the default profile against the same data;
  - an unknown order is 404 where the contract says so.
- **AC-5** — Given an order `O` (orderId), when `GET /api/query/orders/O` is called, then it returns
  `O` as `OrderDto`, with its `eventVersion`. Given an unknown orderId, then 404 with the framework's
  error body.
- **AC-6** — Given a root order `R` with children `C1` and `C2`, and a grandchild `G` of `C1`, all with
  `rootOrderId = R`, and an unrelated order `X`, when `GET /api/query/orders/R/tree` is called, then
  it returns exactly `R`, `C1`, `C2` and `G`, each with its `parentOrderId`. Given an order with no
  children, then the list holds only that order. Given an unknown orderId, then 404.
- **AC-7** — Given the hidden `/api/orders/**` endpoints are removed, when `GET /api/orders` or
  `GET /api/orders/orderId/{id}` is called on either profile, then 404. The generated query API
  (`oms-query-api.yml`) declares `getOrder` and `getOrderTree`, and the springdoc document of a
  running instance lists both.
- **AC-8** — Given a primary and a replica subscribed to it, with the query instance on the replica,
  when an order is created on the primary and later archived from it (SPEC-0052), then:
  - before archiving, `GET /api/query/orders/{orderId}` on the query instance returns it within the
    replication lag;
  - after archiving, the primary returns 404 for it, and the query instance still returns it, with
    its events and executions.
- **AC-9** — Given the replica in sync, when `/actuator/health` is read on the query instance, then it
  is `UP`, and its `replication` component shows the lag in milliseconds, at most the configured
  maximum.
  - Given the replica's subscription disabled while the primary keeps writing, when health is read
    after more than the maximum lag (`oms.query.max-replication-lag`, small in the test), then the
    `replication` component and the overall status are `DOWN`, and the reported lag exceeds the
    maximum.
  - Given the subscription re-enabled, then it returns to `UP`.
  - Given the default profile, there is no `replication` component.
- **AC-10** — Given the root `docker-compose.yml`, when the stack is up, then:
  - `oms-query` is healthy (`/actuator/health` `UP` on port 8093);
  - an order sent to oms-core on 8090 can be read from 8093 within 10 seconds;
  - `POST http://localhost:8093/api/command/execute` is 404;
  - Mimir has series with `service_name="oms-query"`.

  Proven by a scripted smoke check, recorded as evidence.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-knowledge-base; root `docker-compose.yml` |
| Contracts (OpenAPI / Avro) | `oms-query-api.yml`: two operations added (additive, version 2.8.0). No Avro change. Hidden `/api/orders/**` removed, outside the contract (see BREAKING above) |
| Data (tables, migrations) | None expected on the primary. If lag measurement needs a replicated heartbeat, the design adds one table through a new changeset in the published set |
| Events / Kafka topics | None. The query instance consumes and produces nothing |
| Consumers (oms-ui, oms-mcp-server, downstream) | None change. oms-ui and oms-streaming-service keep calling 8090. `LoadSuiteRunnerTest` moves off `/api/orders/orderId/{id}` |
| Knowledge base | `framework/query-engine.md`, `architecture/concepts/state-store.md`, `architecture/concepts/retention-and-archive.md`, `architecture/concepts/target-architecture.md` §7.1 and §10 status, `infrastructure/local-docker-stack.md`, `domain/interfaces/` query API page; ADR-003 gets a note that a replica-backed query service now exists |

## Open Questions

- [resolved] Does the query service need its own replica, or the SPEC-0052 one? → The SPEC-0052
  replica, as the requester directed on 2026-11-16: one replica for query separation and archive.
- [resolved] Should oms-ui and oms-streaming-service read from the query service? → assumption: no,
  not in this ticket (see Out of scope). Reversible by changing two URLs.
- [resolved] What should health say when the replica lags? → assumption: `DOWN` above
  `oms.query.max-replication-lag`, default 30 s, so a load balancer stops sending reads to a stale
  instance. The lag is always shown. Reversible by configuration.
- [resolved] Which port? → assumption: 8093, which no service uses.
- [resolved] Removing the hidden `/api/orders/**`: is it acceptable? → assumption: yes. It is outside
  the contract and has no consumer besides an oms-core test. It is declared BREAKING above so the
  approval sees it. If it must stay, it can be kept for a deprecation period at no cost to the rest.
- [resolved] Should the tree be nested or flat? → assumption: flat `OrderDto` list. Every order
  carries `parentOrderId`, the shape matches `/search`, and no new schema is needed. Trees don't
  exist in production yet (SPEC-0022 is open), so the shape can still change.
- [deferred] How to serve the operations screens (outbox, dead letters) from the query side. →
  The outbox isn't replicated and dead letters live in Kafka. They stay on oms-core, which the UI
  already calls.
