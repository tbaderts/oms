# oms-core

**The command and query service of the OMS.** It takes commands over REST and Kafka and applies each
one in a single transaction through a declared task pipeline. Every state change is recorded in an
append-only event log, and the results reach Kafka through a transactional outbox.

| | |
| --- | --- |
| HTTP port | `8090` |
| Read-only profile | `query`, the `oms-query` container on `8093`, reading the replica |
| Stack | Java 25, Spring Boot 4.1, Spring Data JPA, Spring Kafka, Liquibase, Avro |
| Talks to | PostgreSQL, Kafka + Schema Registry, Keycloak, oms-price-service |
| Package | `org.omslab.core` (shared framework in `org.omslab.common`) |

## Purpose

oms-core owns the order book. It is the only service that changes an order. Clients, traders, the
venue and operations all reach it with commands, and each command either changes the order
completely or not at all. Everything else in the system reads what oms-core publishes:

- the blotter (through oms-streaming-service);
- the venue (oms-exchange-simulator);
- the read-only query service on the replica.

## Architecture

![oms-core components](docs/images/oms-core-architecture.svg)

- **Command path.** `CommandController` (REST) and `CommandListener` (Kafka) hand every command to
  the `CommandDispatcher`.
  - `CommandRegistrations` declares each command type once: the role it needs, how its payload is
    mapped, whether it is checked for duplicates, and the processor that runs it.
  - The controller checks the role (`CommandAuthorizer`). The dispatcher begins the command's
    transaction and runs the processor; an `APPLIED` `command_log` row is written inside that
    transaction, a `REFUSED` or `FAILED` row after it has rolled back (SPEC-0137).
- **Pipelines.** A processor runs its `TaskPipeline` through the `TaskOrchestrator`; the pipeline
  is the one list of tasks it declares.
  - The order rules and the state machine decide what is allowed.
  - `OrderEventAppender` writes the event and the outbox row in the same commit as the new state.
- **Query path.** `OrderQueryService`, `ExecutionQueryService` and the history readers answer
  read-only requests.
  - Typed filters become JPA specifications, and every read is limited to the caller's account
    entitlements.
  - Started in profile `query` against the replica, the same image is the read-only service
    `oms-query` on port 8093.
- **Publishing.** `OutboxRelay` runs only on the instance that holds leadership. It drains the
  outbox in id order to `oms_orders`, `oms_executions` and `oms_order_executions`, retries until the broker accepts a
  message, parks messages that exhaust their retries, and deletes rows once they are published.

![command pipeline](docs/images/command-pipeline.svg)

This arrangement holds three properties, and each one has a test:

- **A refused command leaves no trace.** The orchestrator reports task failures as results rather
  than exceptions, so a processor marks its transaction rollback-only when its pipeline fails. Only
  the command's `command_log` entry remains.
- **A published event is never lost.** The outbox row commits with the state change. The relay
  retries until the broker accepts it, and the `oms.outbox.stuck` gauge shows messages that ran
  out of retries.
- **An order's events are ordered and complete.** `(order_id, version)` is unique, the relay drains
  in id order, and `OrderReplayService.replay` must agree with the live row.

## Core features

- **Order lifecycle.** Covers create, place (a market order from a client order), accept, reject,
  cancel and replace requests with their venue answers, plus expire and close.
  - The state machine allows only the transitions listed in
    [order state](../oms-knowledge-base/domain/model/order-state.md).
- **Fills.** A fill raises `cumQty`, lowers `leavesQty` and updates `avgPx`. It is unique on
  `(orderId, execId)`, so a replayed fill is refused rather than counted twice.
  - Operations can bust, whack or correct a fill.
  - Fills on a child order roll up to its parent.
- **Optimistic versions.** An order's `version` is that of its latest event. A command may name the
  version it expects, and the order row is locked for the duration of the command.
- **Event log and replay.** `order_events` is partitioned and sequenced per order.
  `OrderReplayService` rebuilds an order from it.
- **Pre-trade checks.** Account limits and reference data (instruments, accounts) are checked
  before an order is accepted. Prices come from oms-price-service, asked before the create's
  transaction, behind a circuit breaker.
- **Scheduled work.** End-of-day expiry and close run per venue trading calendar, together with the
  retention of closed orders and the upkeep of event-log partitions. Leader election makes sure only
  one instance runs them.
- **Queries.** Order search with typed filters, sorting and paging; single orders; order trees;
  fills; event and command history. `/api/v1/metamodel` describes the searchable fields for the UI.
- **Operations views.** Outbox and dead-letter views under `/api/query/admin/**`, and redrive
  under `/api/command/admin/**`.
  They need role `oms-ops`.
- **Observability.** Every command is traced as nested spans: the command, then its processor,
  `pipeline <name>` and `task <name>`, tagged `oms.correlation_id`. Metrics are
  `oms_order_events`, `oms_orders_by_state`, `oms_pipeline_*`, `oms_task_*` and
  `oms_outbox_publish_*`. Traces, metrics and logs are pushed over OTLP to Grafana Alloy.

## Run

oms-core needs PostgreSQL, Keycloak and, for the outbox relay and the command listener, Kafka with
the Schema Registry. The **repository root** `docker-compose.yml` defines all of them. The simplest
way is to run oms-core there too:

```bash
cd ..
./gradlew bootJarAll                       # first: the images copy the jars
docker compose up -d --build               # everything, oms-core included
(cd oms-core && ./gradlew bootJar)         # before a rebuild: the new jar
docker compose up -d --build oms-core      # rebuild and restart only oms-core
```

To run it on the host instead (for a debugger), start the infrastructure first, then:

```bash
cd .. && docker compose up -d postgres broker schema-registry keycloak
cd oms-core
KAFKA_ENABLED=true ./gradlew bootRun
```

There is no switch that turns authentication off, so Keycloak must be running. The `dev` profile
(`--args='--spring.profiles.active=dev'`) skips Liquibase and lets Hibernate create and drop the
schema. Use it only for a throwaway database.

Local tools while the stack runs:

| What | Where |
| --- | --- |
| Swagger UI | http://localhost:8090/swagger-ui.html ("Authorize" takes a bearer token) |
| Health | http://localhost:8090/actuator/health |
| pgAdmin | http://localhost:5050 |
| Grafana | http://localhost:3000 (admin / `secret`), dashboards in the OMS folder |
| Keycloak | http://localhost:8180 (admin / `admin`), realm `oms` |

## Configuration

Settings are in `src/main/resources/application.yml`. Each one can be overridden by an environment
variable. These are the ones worth knowing:

| Variable | Default | Purpose |
| --- | --- | --- |
| `SERVER_PORT` | `8090` | HTTP port |
| `DB_URL` | `jdbc:postgresql://localhost:5432/postgres` | Database (compose: `jdbc:postgresql://postgres:5432/oms`) |
| `DB_USER` / `DB_PASSWORD` | `postgres` / `changeme` | Database credentials |
| `DB_LOCK_TIMEOUT_MS` | `3000` | Longest wait of a pooled session for a lock; a command that meets it is retried (Kafka) or answered 409 retryable (REST). 0 = off |
| `DB_STATEMENT_TIMEOUT_MS` | `30000` | Longest run of one statement; must be above the lock limit. 0 = off |
| `DB_IDLE_IN_TRANSACTION_TIMEOUT_MS` | `60000` | PostgreSQL ends a session idle in a transaction for this long; must be above `OUTBOX_DRAIN_TIMEOUT_MS`. 0 = off |
| `DB_CONNECTION_TIMEOUT_MS` | `5000` | Longest wait for a connection from the pool. 0 = wait without end |
| `REPLICA_DB_URL` | `jdbc:postgresql://localhost:5433/oms_replica` | Replica used by the `query` profile |
| `KAFKA_ENABLED` | `false` | Enables the command listener and the outbox relay |
| `KAFKA_BROKERS` | `localhost:9092` | Bootstrap servers (compose: `broker:29092`) |
| `REGISTRY_URL` | `http://localhost:8081` | Schema Registry |
| `ORDER_TOPIC` | `oms_orders` | Order state changes are published here |
| `EXECUTION_TOPIC` | `oms_executions` | Fills are published here |
| `ORDER_EXECUTION_TOPIC` | `oms_order_executions` | Fills with their order, for booking |
| `COMMAND_TOPIC` | `commands` | Inbound commands; failures go to `commands.oms-core.DLT` |
| `OUTBOX_POLL_INTERVAL_MS` | `200` | Relay poll interval, the publish latency it adds |
| `OUTBOX_BATCH_SIZE` | `500` | Rows the relay claims, publishes and deletes in one transaction; the fastest size measured (SPEC-0142) |
| `OMS_PRICE_SERVICE_URL` | `http://localhost:8098` | oms-price-service |
| `OMS_PRICE_SERVICE_CIRCUIT_FAILURES` | `5` | Consecutive price service failures that open its circuit; `0` switches it off |
| `OMS_PRICE_SERVICE_CIRCUIT_OPEN_FOR` | `30s` | How long MARKET orders are refused without asking, before a trial call |
| `OMS_INSTRUMENT_SYNC_ENABLED` | `true` | Keeps the tradable instruments in step with the price service's listing (SPEC-0182) |
| `OMS_INSTRUMENT_SYNC_INTERVAL` | `PT1H` | Time between two runs |
| `OMS_INSTRUMENT_SYNC_INITIAL_DELAY` | `PT1M` | Time from the start to the first run |
| `OMS_INSTRUMENT_SYNC_READ_TIMEOUT` | `20s` | Longest wait for the listing |
| `OMS_INSTRUMENT_SYNC_MAX_DEACTIVATED_SHARE` | `0.10` | A listing that would deactivate a larger share of the active listed instruments is refused as a whole |
| `OMS_INSTRUMENT_SYNC_MAX_LISTING_AGE` | `P7D` | A listing downloaded longer ago is not applied |
| `OMS_COMMAND_PAYLOAD_LOG` | `INFO` | `DEBUG` logs every dispatched command as one line of JSON (logger `oms.command.payload`); client data (compose: `DEBUG`) |
| `OTLP_EXPORT_ENABLED` | `false` | Traces, metrics and logs over OTLP (compose: `true`) |
| `OTLP_ENDPOINT` | `http://localhost:4318` | OTLP/HTTP base URL of the Alloy agent |
| `TRACING_SAMPLING_PROBABILITY` | `0.1` | Share of traces sampled |
| `OMS_AUTH_ISSUER_URI` | `http://localhost:8180/realms/oms` | The issuer every bearer token must name |
| `OMS_AUTH_JWK_SET_URI` | `http://localhost:8180/realms/oms/protocol/openid-connect/certs` | Where the signing keys are fetched |
| `OMS_AUTH_AUDIENCE` | `oms-core` | The audience every token must carry |
| `OMS_AUTH_PRINCIPAL_CLAIM` | `preferred_username` | The claim recorded as a REST command's principal (else `sub`) |
| `OMS_SECURITY_ROLES_CLAIM` | `realm_access.roles` | Dotted path of the token claim that holds the caller's roles |

With `KAFKA_ENABLED=false` the service still records events and stages outbox rows. The rows stay
staged until a relay runs.

### Database

Liquibase manages the schema (`src/main/resources/db/changelog/`). Hibernate runs with
`ddl-auto: validate` and refuses to start against a schema that does not match the entities. Add
each change as a new changelog file and include it from `db.changelog-master.yaml`. Never edit an
applied changeset.

### Authentication

The command, query, admin-view and metamodel endpoints (`/api/**`) need a JWT bearer token. Without
a valid one the answer is `401` (`urn:oms:error:unauthorized`). `/actuator/health`,
`/actuator/info`, `/v3/api-docs` and Swagger UI stay open. The caller the token names is recorded
as the principal of each REST command and of its events.

What a caller may do depends on the realm roles in its token (`realm_access.roles`):

| Role | May |
| --- | --- |
| `oms-client` | `OrderCreateCmd`, `OrderCancelRequestCmd`, `OrderReplaceRequestCmd` |
| `oms-trader` | `OrderPlaceCmd` |
| `oms-venue` | `OrderAcceptCmd`, `OrderRejectCmd`, `ExecutionCreateCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`, `OrderReplaceCmd` |
| `oms-ops` | `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd`, `OrderExpireCmd`, `OrderCloseCmd`; the admin views and redrive (`/api/query/admin/**`, `/api/command/admin/**`); `/actuator/metrics` |

- **Anything else gets `403`** (`urn:oms:error:forbidden`), plus one WARN log line naming the
  principal, the command type or path, and the roles held.
- **A refused command is never dispatched**, and it is not logged in `command_log`.
- **Queries are open to every authenticated caller.**
- **Kafka and scheduler commands are not role-checked.** The exchange simulator answers over Kafka
  and needs no role.

Tokens come from **Keycloak**: the compose service `keycloak` on port 8180, realm `oms`, imported
from `keycloak/oms-realm.json`. These are the dev clients and users:

| Client or user | Holds | Secret or password (dev default) |
| --- | --- | --- |
| client `oms-dev-tools` | `oms-client` | `$OMS_DEV_TOOLS_CLIENT_SECRET` (`dev-tools-secret`) |
| client `oms-venue-dev` | `oms-venue` | `$OMS_VENUE_DEV_SECRET` (`dev-venue-secret`) |
| client `oms-ops-dev` | `oms-ops` | `$OMS_OPS_DEV_SECRET` (`dev-ops-secret`) |
| user `trader-1` | `oms-client`, `oms-trader` | `$OMS_DEV_USER_PASSWORD` (`trader-1`) |
| user `ops-1` | `oms-ops` | `$OMS_DEV_OPS_PASSWORD` (`ops-1`) |

```bash
TOKEN=$(curl -s -u oms-dev-tools:dev-tools-secret -d grant_type=client_credentials \
  http://localhost:8180/realms/oms/protocol/openid-connect/token | jq -r .access_token)
curl -H "Authorization: Bearer $TOKEN" http://localhost:8090/api/query/search
```

- **PowerShell:** `Import-Module ./scripts/OmsAuth.psm1`, then pass `-Headers (Get-OmsAuthHeader)`
  (or `Get-OmsOpsAuthHeader`). The smoke scripts work this way.
- **`.http` files:** `rest.http` and `tools/api-templates/*.http` start with `token`, `venueToken`
  and `opsToken` requests.
- **Tests:** they need no Keycloak. `TestJwtIssuer` signs tokens with a local key, and
  `token(user, OmsRole...)` puts the roles in the token.

## Testing

```bash
./gradlew test              # unit tests only: no Docker, about 30 s
./gradlew integrationTest   # Testcontainers Postgres and Kafka, about 11 min
./gradlew check             # both (what spec verify runs)
./gradlew integrationTest --tests 'org.omslab.core.integration.EndOfDayIntegrationTest'
```

Integration tests need a running Docker daemon. They cover:

- the Liquibase migrations;
- the order lifecycle;
- the event-sourcing properties above;
- Kafka command consumption.

A test class that needs Docker carries `@Tag("integration")`, inherited from
`AbstractKafkaPostgresIntegrationTest`. `test` leaves those classes out, and `TestTierGuard` fails
any class that needs Docker but has no tag.

## Code generation

Contracts live in [oms-contracts](../oms-contracts/). That module publishes the generated models
(`org.omslab.common.model.{cmd,query,msg}`). oms-core generates the server interfaces it
implements from the command and query specs: `ExecuteApi`, `SearchApi`, `OrdersApi`,
`ExecutionsApi`, `AdminApi` and `RedriveApi`. They are generated during `compileJava` into
`build/generated/`, and nothing is checked in:

```bash
./gradlew openApiGenerateCmd openApiGenerateQuery
```

To change a request or response shape, edit the spec in `oms-contracts/src/main/openapi/` and
rebuild. Never hand-write a model that a spec already covers.

## Endpoints

| Path | Purpose |
| --- | --- |
| `POST /api/command/execute` | Submit a command |
| `GET /api/query/search` | Search orders with typed filters, sorting and paging |
| `GET /api/query/**` | Single orders, trees, fills, event and command history |
| `/api/query/admin/**` | Outbox and dead-letter views (role `oms-ops`) |
| `POST /api/command/admin/**/redrive` | Redrive an outbox message or a dead letter (role `oms-ops`) |
| `GET /api/v1/metamodel` | Field metadata for UI filter builders |
| `GET /swagger-ui.html` | API documentation |
| `GET /actuator/health` | Health, including `leadership` and, in profile `query`, `replica` |

`rest.http` has a runnable example for each endpoint. Send its `token` request first.

## Further reading

- [oms-core in the system context](../oms-knowledge-base/architecture/context/oms-core.md)
- [Task orchestrator](../oms-knowledge-base/framework/task-orchestrator.md),
  [state machine](../oms-knowledge-base/framework/state-machine.md),
  [query engine](../oms-knowledge-base/framework/query-engine.md)
- [State store](../oms-knowledge-base/architecture/concepts/state-store.md) and
  [transaction handling](../oms-knowledge-base/architecture/patterns/transaction-handling.md)
- [Observability](../oms-knowledge-base/infrastructure/observability.md): dashboards, alerts and runbooks
