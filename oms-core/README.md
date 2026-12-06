# OMS Core

The command and query service of the OMS. Accepts commands over REST and Kafka, applies them through
task pipelines, records every state change in an event log, and publishes the results to Kafka via a
transactional outbox.

Runs on port **8090**.

## Features

- Order creation, acceptance, and execution (fill) processing
- Event log with a per-order sequence, replayable via `OrderReplayService`
- Transactional outbox with a polling relay for guaranteed publication to Kafka
- Dynamic query API with filter, sort, and pagination support
- Avro serialization against a Confluent Schema Registry
- Liquibase-managed schema
- Prometheus metrics and OpenTelemetry tracing

## Prerequisites

- **Java 25** (provisioned automatically via the Gradle toolchain)
- Docker, for the local infrastructure stack and for integration tests (Testcontainers)

## Build and run

```bash
./gradlew build            # full build: unit and integration tests
./gradlew build -x test    # skip tests
./gradlew bootRun          # run against the infrastructure started below
```

Infrastructure (Postgres, Kafka, Schema Registry, observability) is defined in the **repository
root** `docker-compose.yml`, not in this directory:

```bash
cd ..
docker compose up -d
```

To run oms-core itself in a container, build the whole stack from the root compose file — it builds
this module's `Dockerfile` for you:

```bash
cd .. && docker compose up -d --build oms-core
```

## Configuration

Settings live in `src/main/resources/application.yml` and are overridable by environment variable.
The ones worth knowing:

| Variable | Default | Purpose |
| --- | --- | --- |
| `SERVER_PORT` | `8090` | HTTP port |
| `DB_URL` | `jdbc:postgresql://localhost:5432/postgres` | Database |
| `KAFKA_ENABLED` | `false` | Enables the command listener and the outbox relay |
| `KAFKA_BROKERS` | `localhost:9092` | Bootstrap servers |
| `REGISTRY_URL` | `http://localhost:8081` | Schema Registry |
| `ORDER_TOPIC` | `oms_orders` | Order state changes are published here |
| `EXECUTION_TOPIC` | `oms_executions` | Fills are published here |
| `COMMAND_TOPIC` | `commands` | Inbound commands; failures go to `commands.DLT` |
| `OUTBOX_POLL_INTERVAL_MS` | `200` | Relay poll interval, i.e. added publish latency |
| `OTLP_EXPORT_ENABLED` | `false` | Traces, metrics and logs over OTLP (SPEC-0033) |
| `OTLP_ENDPOINT` | `http://localhost:4318` | OTLP/HTTP base URL, the Alloy agent |
| `TRACING_SAMPLING_PROBABILITY` | `0.1` | Share of traces sampled |
| `OMS_AUTH_ISSUER_URI` | `http://localhost:8180/realms/oms` | The issuer every bearer token must name (SPEC-0097) |
| `OMS_AUTH_JWK_SET_URI` | `http://localhost:8180/realms/oms/protocol/openid-connect/certs` | Where the signing keys are fetched |
| `OMS_AUTH_AUDIENCE` | `oms-core` | The audience every token must carry |
| `OMS_AUTH_PRINCIPAL_CLAIM` | `preferred_username` | The claim recorded as a REST command's principal (else `sub`) |
| `OMS_SECURITY_ROLES_CLAIM` | `realm_access.roles` | Dotted path of the token claim holding the caller's roles (SPEC-0098) |

With `KAFKA_ENABLED=false` the service still records events and stages outbox rows; they simply stay
staged until a relay runs.

## Authentication

The command, query, admin-view and metamodel endpoints (`/api/**`) need a JWT bearer token
(SPEC-0097); without a valid one the answer is `401` (`urn:oms:error:unauthorized`).
`/actuator/health`, `/actuator/info`, `/v3/api-docs` and Swagger UI stay open. The caller the token
names is recorded as the principal of each REST command and its events.

### Roles

What a caller may do depends on the realm roles in its token (`realm_access.roles`, SPEC-0098):

| Role | May |
| --- | --- |
| `oms-client` | `OrderCreateCmd`, `OrderCancelRequestCmd`, `OrderReplaceRequestCmd` |
| `oms-trader` | `OrderPlaceCmd` |
| `oms-venue` | `OrderAcceptCmd`, `OrderRejectCmd`, `ExecutionCreateCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`, `OrderReplaceCmd` |
| `oms-ops` | `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd`, `OrderExpireCmd`, `OrderCloseCmd`; the Admin views (`/api/query/admin/**`); `/actuator/prometheus`, `/actuator/metrics`, `/actuator/projections` |

Anything else is `403` (`urn:oms:error:forbidden`), with one WARN log line naming the principal,
the command type or path and the roles held; a refused command is never dispatched or logged in
`command_log`. Queries are open to every authenticated caller. Kafka and scheduler commands are not
role-checked: the exchange simulator answers over Kafka and needs no role. The role of each command
type is declared on its entry in `CommandRegistrations`.

Tokens come from **Keycloak**, the compose service `keycloak` on port **8180** (realm `oms`,
imported from `keycloak/oms-realm.json`). There is no switch that turns authentication off, so
start it before a host-native `bootRun`:

```bash
cd .. && docker compose up -d keycloak
```

A dev token for scripts and manual calls: client **`oms-dev-tools`**, client-credentials grant,
secret `$OMS_DEV_TOOLS_CLIENT_SECRET` (dev default `dev-tools-secret`):

```bash
TOKEN=$(curl -s -u oms-dev-tools:dev-tools-secret -d grant_type=client_credentials   http://localhost:8180/realms/oms/protocol/openid-connect/token | jq -r .access_token)
curl -H "Authorization: Bearer $TOKEN" http://localhost:8090/api/query/search
```

In PowerShell, `scripts/OmsAuth.psm1` does it: `Import-Module ./scripts/OmsAuth.psm1`, then
`Invoke-RestMethod ... -Headers (Get-OmsAuthHeader)`. The smoke scripts use it. `rest.http` and
`tools/api-templates/*.http` start with a `token` request. People sign in through oms-ui as
`trader-1` (password `$OMS_DEV_USER_PASSWORD`, dev default `trader-1`).

Venue and ops tokens in dev (SPEC-0098): client **`oms-venue-dev`** (role `oms-venue`, secret
`$OMS_VENUE_DEV_SECRET`, default `dev-venue-secret`) and client **`oms-ops-dev`** (role `oms-ops`,
secret `$OMS_OPS_DEV_SECRET`, default `dev-ops-secret`). `oms-dev-tools` holds `oms-client`; user
`trader-1` holds `oms-client` and `oms-trader`; user **`ops-1`** (password `$OMS_DEV_OPS_PASSWORD`,
default `ops-1`) holds `oms-ops` for oms-ui's Outbox and Dead letters tabs.

```bash
OPS=$(curl -s -u oms-ops-dev:dev-ops-secret -d grant_type=client_credentials   http://localhost:8180/realms/oms/protocol/openid-connect/token | jq -r .access_token)
curl -H "Authorization: Bearer $OPS" http://localhost:8090/actuator/prometheus
```

In PowerShell: `Get-OmsOpsAuthHeader` from `scripts/OmsAuth.psm1`. The `.http` templates have
`venueToken` and `opsToken` requests for the commands that need them. The load suite takes its ops
token from `OMS_LOAD_OPS_TOKEN`, else client credentials of `oms-ops-dev`.

Tests need no Keycloak: they sign tokens with a local key (`TestJwtIssuer`; `token(user, OmsRole...)`
puts the roles in `realm_access.roles`).

## Architecture

See the knowledge base for the full picture: [system context](../oms-knowledge-base/architecture/context/system-context.md),
[state store](../oms-knowledge-base/architecture/concepts/state-store.md) and
[target architecture](../oms-knowledge-base/architecture/concepts/target-architecture.md).
The short version of the write path:

```text
command (REST or Kafka)
  -> CommandProcessor            @Transactional
       -> TaskOrchestrator       validate, assign, persist, record
            -> orders            current state
            -> order_events      append-only log, sequenced per order
            -> outbox            staged for Kafka, same transaction
  -> OutboxRelay                 polls, publishes, deletes
       -> oms_orders / oms_executions
```

Three properties this arrangement is built to hold, each of which has a test:

- **A rejected command leaves no trace.** The orchestrator reports task failures as results rather
  than exceptions, so the processors mark the transaction rollback-only when a pipeline fails.
- **A published event is never lost.** The outbox row commits with the state change; the relay
  retries until the broker accepts it, and surfaces exhausted messages via `oms.outbox.stuck`.
- **An order's events are ordered and complete.** `(order_id, version)` is unique, the relay drains
  in id order, and `OrderReplayService.replay` must agree with the live row.

## Database

Schema is managed by Liquibase (`src/main/resources/db/changelog/`); Hibernate runs with
`ddl-auto: validate` and will refuse to start against a schema that does not match the entities.

Add changes as a new changelog file and include it from `db.changelog-master.yaml`. Never edit an
applied changeset.

## Testing

```bash
./gradlew test              # unit tests only: no Docker, about 30 s
./gradlew integrationTest   # integration tests: Testcontainers Postgres and Kafka, about 11 min
./gradlew check             # both (what spec verify runs)
./gradlew integrationTest --tests 'org.example.oms.integration.EndOfDayIntegrationTest'
```

Integration tests use Testcontainers and require a running Docker daemon. They cover the Liquibase
migrations, the order lifecycle, the event-sourcing invariants above, and Kafka command consumption.
A test class that needs Docker carries `@Tag("integration")`, inherited from
`AbstractKafkaPostgresIntegrationTest`; `test` leaves those out and fails an untagged one
(`TestTierGuard`, SPEC-0091). Results: `build/test-results/test/` and
`build/test-results/integrationTest/`. From the repository root, `./gradlew buildAll` runs every
module's unit tests and `./gradlew checkAll` everything.

## Code generation

Contracts live in **[oms-contracts](../oms-contracts/)**, not here. That module owns the OpenAPI
specs and the Avro schemas, and publishes the generated models
(`org.example.common.model.{cmd,query,msg}`) as a jar this module depends on.

What is still generated locally is only the two API interfaces this module implements —
`ExecuteApi` and `SearchApi` — because they are servlet-flavoured and specific to oms-core:

```bash
./gradlew openApiGenerateCmd openApiGenerateQuery
```

Both run as part of `compileJava` and land in `build/generated/`. Nothing is checked in.

To change a request or response shape, edit the spec in `oms-contracts/src/main/openapi/` and
rebuild; the models update everywhere at once. Do not hand-write models that a spec already covers.

## Endpoints

| Path | Purpose |
| --- | --- |
| `POST /api/command/execute` | Submit a command |
| `GET /api/query/search` | Query orders with dynamic filters |
| `GET /api/v1/metamodel` | Field metadata for UI filter builders |
| `GET /swagger-ui.html` | API documentation ("Authorize" takes a bearer token) |
| `GET /actuator/health` | Health check (no token) |
| `GET /actuator/prometheus` | Metrics (role `oms-ops`) |

`rest.http` holds runnable examples for each; send its `token` request first.
