---
type: Architecture
title: "Local Docker Stack"
description: "The root docker-compose.yml: every OMS service and its infrastructure with ports, how to start, rebuild and reset it, the development users and clients of Keycloak, host-native runs and the smoke tests."
tags: [infrastructure, docker, docker-compose, local-development]
status: stable
updated: "2027-01-01T17:37:57Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-core/keycloak/oms-realm.json"
  - resource: "repo:oms-core/Dockerfile"
  - resource: "repo:oms-core/scripts/lgtm-smoke-test.ps1"
relations:
  decidedBy: [ADR-006, ADR-007]
---
# Local Docker Stack

One `docker-compose.yml` at the repository root builds and runs the whole OMS. There are no
per-module compose files and no Kubernetes manifests. A disposable k3d cluster for scaling tests, and
Cozystack as a candidate for a shared environment, are decided but not built
([ADR-006](../architecture/decisions/ADR-006-local-kubernetes-platform.md)).

```bash
./gradlew bootJarAll                          # first: the images copy the jars from build/libs
docker compose up -d --build                  # everything
(cd oms-core && ./gradlew bootJar)            # the same for one service
docker compose up -d --build oms-core         # rebuild and restart one service
docker compose --profile two-instances up -d   # with a second oms-core on port 8095
docker compose up -d --remove-orphans         # after a service was removed (drops old containers)
```

## Services

| Group | Service | Port(s) | Notes |
|---|---|---|---|
| OMS | `oms-core` | 8090 | [oms-core](../architecture/context/oms-core.md). Configures `XSIM`, the exchange simulator's venue, as a 24-hour, every-day test venue (`SPRING_APPLICATION_JSON`), so its DAY orders expire at the next 17:00 New York and its end of day runs every day; other venues follow the shipped calendar (XNAS by default; `XNYS` logs an unknown-venue WARN and uses XNAS), see [Order Expiry and Close](../capabilities/order-expiry-and-close.md) |
| | `oms-core-2` | 8095 | Only with the profile `two-instances`: a second `oms-core` with the same configuration, started once the first is healthy. The two share the partitions of the command topic, one of them leads the relay, and one, not always the same, leads the schedulers |
| | `oms-query` | 8093 | The read-only query service: the `oms-core` image in profile `query` against `postgres-replica`. Serves `/api/query/**` without the admin views, no commands; health `DOWN` above the replication lag limit; details at `/actuator/health/replica` ([State Store](../architecture/concepts/state-store.md#read-only-query-service)) |
| | `streaming-service` | 8092 HTTP, 7000 RSocket | [Streaming Service](../architecture/context/streaming-service.md) |
| | `exchange-simulator` | 8094 | [Exchange Simulator](../architecture/context/exchange-simulator.md) |
| | `oms-ui` | 8080 | [OMS UI](../architecture/context/oms-ui.md) |
| | `keycloak` | 8180 | The development identity provider ([ADR-007](../architecture/decisions/ADR-007-development-identity-provider.md)); see [Identity provider](#identity-provider) |
| | `price-service` | 8098 | [Price Service](../architecture/context/price-service.md); holds the market data key; volume `price-data` |
| Messaging | `broker` (Kafka) | 9092, 9101 JMX | Confluent Platform 7.9 |
| | `schema-registry` | 8081 | The producers register their schemas themselves (`KAFKA_AUTO_REGISTER_SCHEMAS=true`); elsewhere `registerSchemas` of oms-contracts does it |
| | `control-center` | 9021 | Confluent Control Center |
| Data | `postgres` | 5432 | PostgreSQL 18; schema by Liquibase from oms-core; `wal_level=logical`, `max_slot_wal_keep_size=2GB` |
| | `postgres-replica` | 5433 | The archive replica: a logical replica of the order history that keeps rows archived from `postgres`. oms-core migrates it and subscribes it at start-up ([Retention and Archive](../architecture/concepts/retention-and-archive.md)) |
| | `pgadmin` | 5050 (`PGADMIN_PORT`) | Database UI |
| Observability | `grafana` | 3000 | admin / `$GF_SECURITY_ADMIN_PASSWORD` (default `secret`) |
| | `grafana-mcp` | 8096 | Grafana MCP server, registered in `.mcp.json` as `grafana` |
| | `alloy` | 4317 gRPC, 4318 HTTP, 12345 UI | The single telemetry agent; it also scrapes `kafka-exporter` and reads both databases with its built-in Postgres exporter, logging in with `POSTGRES_USER` / `POSTGRES_PASSWORD` and `REPLICA_DB_USER` / `REPLICA_DB_PASSWORD` from its environment, and has no `depends_on` on them so that it reports them down |
| | `kafka-exporter` | none (in-network 9308) | Broker-side Kafka metrics (consumer-group lag, topics), scraped by Alloy. A container of its own so that an unreachable broker only restarts it, never Alloy |
| | `loki`, `mimir`, `tempo` | 3100, 9009, 3200 | Logs, metrics, traces |
| | `alert-sink` | none (in-network `alert-sink:8080`) | Default target of the OMS alert webhook: logs each notification, see `docker logs alert-sink`. Grafana's `OMS_ALERT_WEBHOOK_URL` (default `http://alert-sink:8080/`) points elsewhere to deliver alerts to a real channel |

The [Knowledge Server](../tools/knowledge-server.md) (`kb-server` on 8091, `kb-explorer` on 8097)
is not part of this stack. It has its own `docker-compose.yml` in the
[knowledge-server](https://github.com/tbaderts/knowledge-server) checkout, started with this
knowledge base as its repository.

All services share the `app-net` network. The Java services take their telemetry settings
from the `x-otlp-env` anchor (`OTLP_EXPORT_ENABLED=true`, `OTLP_ENDPOINT=http://alloy:4318`,
sampling 1.0). Details: [Observability](observability.md).

**oms-ui and order entry.** The `oms-ui` image includes oms-contracts, passed as the
named build context `oms-contracts` (`additional_contexts`). Its order entry reads
`OMS_UI_SESSION_ID`, the session its orders are sent under (default `OMS-UI`). Instrument lookup
and quotes go to the price service (`PRICE_SERVICE_URL=http://price-service:8098`).

**The price service.** `price-service` owns market data for oms-ui and the exchange
simulator ([Price Service](../architecture/context/price-service.md)).
- **The key:** `ALPHAVANTAGE_API_KEY`, set in a root `.env` file (git-ignored), goes to this
  service only. Without it, quotes are end-of-day closes.
- **Its data:** the volume `price-data`, mounted at `/data`, holds the instrument list, the learned
  closes and the operator's end-of-day files.
- **Adding closes:** copy a CSV into `/data/eod/`, e.g.
  `docker cp closes.csv oms-price-service:/data/eod/`. It is picked up within a minute.
- **Building:** like the simulator, the image copies the jar from `build/libs`, so run
  `./gradlew bootJar` in `oms-price-service` first.

## Who can reach the ports

**Only this computer.** Every published port is bound to `127.0.0.1`, because the stack runs with development
passwords and some of its services ask for no token. A new port is written as
`"127.0.0.1:<host>:<container>"`; `ComposePublishedPortsTest` in oms-core fails for any other address, and when
the ports differ from the table above.

- **Containers from before this rule** (SPEC-0201) keep their open ports until they are created again:
  `docker compose up -d`, or `docker compose --profile two-instances up -d` if `oms-core-2` exists, which the
  plain command leaves as it is. This **deletes the Kafka messages, the registered schemas, the stored logs,
  metrics and traces, and what was added in Keycloak's admin console**, because those services have no volume.
  Handle waiting dead letters first. The databases, `price-data`, Grafana and pgAdmin keep their data.
- **Docker Engine before 28.0** on Linux lets computers on the same network segment reach ports on `127.0.0.1`.
  Update it, or run the stack on a trusted network only.
- **From another device,** open an SSH tunnel to the computer that runs the stack. The addresses stay
  `localhost`, which oms-ui and its sign-in need:

  ```bash
  ssh -L 8080:localhost:8080 -L 8090:localhost:8090 -L 7000:localhost:7000 -L 8180:localhost:8180 <user>@<computer>
  ```

- **A container outside the stack,** such as the [Knowledge Server](../tools/knowledge-server.md), reaches the
  ports through `host.docker.internal` with Docker Desktop. With Docker Engine on Linux that name is the
  address of the Docker bridge, where the ports do not listen. Use the stack's network and service names
  instead. For the telemetry of the Knowledge Server, set `OTLP_ENDPOINT=http://alloy:4318` in its `.env`,
  start it, and then connect it, each time its container was created anew:

  ```bash
  docker network connect oms_app-net kb-server
  ```

## Resetting the database

Remove the database volumes to start empty, or after a change that says so in the [log](../log.md):

```bash
node oms-core/scripts/reset-databases.mjs                    # dry run: shows what would go
node oms-core/scripts/reset-databases.mjs --execute --start  # asks, builds, deletes and starts the stack
```

Without `--start` it only stops the stack and deletes the volumes. The same by hand:

```bash
./gradlew buildAll        # the images copy the jars from build/libs (oms-ui builds its own), so build them first
docker compose --profile two-instances down
docker volume rm oms_postgres oms_postgres-replica
docker compose up -d --build
```

- `down` also drops the Kafka messages, the registered schemas and the stored logs, metrics and traces: the broker, the
  registry, Loki, Mimir and Tempo have no volume.
- The profile also stops a second instance (`oms-core-2`), which a plain `down` leaves running. To start it again:
  `docker compose --profile two-instances up -d --build`.
- `price-data` (closes and instruments), `grafana-storage` and `pgadmin` stay.
- Remove both volumes. After SPEC-0190 it is not enough to empty the primary, for example with `db-cleanup.ps1` without
  `-IncludeReplica`: the primary then starts, but the replica still holds orders and refuses the new schema with
  `[replica] not ready` in the oms-core log. The first new order stops replication of every table, and the primary keeps
  its write-ahead log for the replica up to `max_slot_wal_keep_size`.

Reset also when an outbox row or a Kafka message names an Avro class that no longer exists, for example after a
package was renamed: the relay refuses such a row and parks it. The Schema Registry does not warn, because its
check compares only the short record names.

## Identity provider

oms-core and the query service accept only bearer tokens from `keycloak`. It imports
realm `oms` from `oms-core/keycloak/oms-realm.json` at start (`--import-realm`; an existing realm
is kept, so re-create the container after changing the file: `docker compose rm -sf keycloak`).

### Development users, clients and roles

- **Realm roles**: `oms-client`, `oms-trader`, `oms-venue` and `oms-ops`, in the access
  token's `realm_access.roles`. What each may do:
  [Command API](../domain/interfaces/command-api.md#roles-per-command-type).
- **User `trader-1`** for oms-ui, password `$OMS_DEV_USER_PASSWORD` (default `trader-1`); roles
  `oms-client` and `oms-trader`; entitled to every seeded account (group `oms-dev-accounts`).
- **User `ops-1`** for oms-ui's Outbox and Dead letters tabs, password `$OMS_DEV_OPS_PASSWORD`
  (default `ops-1`); role `oms-ops`; entitled to every account (group `oms-all-accounts`).
- **Client `oms-ui`:** public, authorization code with PKCE, redirects to `localhost:8080` and
  `localhost:3000`.
- **Client `oms-dev-tools`:** confidential, client credentials, secret
  `$OMS_DEV_TOOLS_CLIENT_SECRET` (default `dev-tools-secret`); for the scripts, the notebook, the
  `.http` templates and the load suite; role `oms-client`.
- **Client `oms-venue-dev`:** confidential, client credentials, secret `$OMS_VENUE_DEV_SECRET`
  (default `dev-venue-secret`); role `oms-venue`, for venue commands sent by hand
  (`venueToken` in the `.http` templates). The exchange simulator needs no role: it answers over Kafka.
- **Client `oms-ops-dev`:** confidential, client credentials, secret `$OMS_OPS_DEV_SECRET` (default
  `dev-ops-secret`); role `oms-ops`, for operator commands and
  `/actuator/metrics` (`Get-OmsOpsAuthHeader` in `OmsAuth.psm1`, `opsToken` in `lifecycle.http`, the
  load suite's ops token).

### Accounts in the token

- **Account entitlements:** the access token's `oms_accounts` claim lists the
  accounts a caller may read through the query API and the streams; `*` means every account. Users
  get it from their groups' `oms_accounts` attribute (oms-ui's mapper aggregates them); the
  client-credentials clients `oms-dev-tools`, `oms-venue-dev` and `oms-ops-dev` carry a hardcoded
  `["*"]`. A token without the claim reads nothing. To restrict a user, give them a group with
  fewer accounts. oms-streaming-service has no client: it validates each subscriber's token
  and reads the snapshot with it.
- **Admin console:** `http://localhost:8180`, `admin` / `$KEYCLOAK_ADMIN_PASSWORD` (default `admin`).

The defaults are development values like `GF_SECURITY_ADMIN_PASSWORD`; override them in a root
`.env`. Every token names the issuer `http://localhost:8180/realms/oms` (`KC_HOSTNAME`), whichever
host fetched it; containers fetch the signing keys in-network from `keycloak:8180`
(`OMS_AUTH_ISSUER_URI`, `OMS_AUTH_JWK_SET_URI`). Service clients carry their client id as
`preferred_username`, which oms-core records as the principal. Until Keycloak is ready (20–30 s)
oms-core answers `401` and logs a WARN.

**Actuator access.** On oms-core (8090) and the query service (8093)
`/actuator/health` (with `/actuator/health/leadership` and `/actuator/health/replica`) and
`/actuator/info` need no token. Every other actuator endpoint (`metrics`, the `/actuator` index) answers `401` without a token and `403` without `oms-ops`.

## Two instances and JVM options

**Memory.** Each `oms-core` may use 2 GB of heap. Two instances do not run in a Docker VM of 4 GB: on
2026-12-25, with only the services a load run needs, its memory and swap were full and a single create took
more than 10 s. Give Docker about 8 GB.

**JVM options.** `OMS_CORE_JAVA_TOOL_OPTIONS` is passed to both instances as `JAVA_TOOL_OPTIONS` and is empty by
default. It is meant for a profiling run, for example a flight recording (see
[Mission Control](../tools/mission-control.md#7-stepped-runs-and-the-write-cost-profile)).

## Host-native runs

Services can also run with `./gradlew bootRun` on the host, against the infrastructure containers.
They then use `localhost` endpoints and have OTLP export off unless `OTLP_EXPORT_ENABLED=true` is
set. oms-core validates tokens against `http://localhost:8180` by default, so start the identity
provider first: `docker compose up -d keycloak` (there is no switch that turns authentication off). The developer cockpit and mission control always run on the host.

**The query service host-native.** Run `./gradlew bootRun` in oms-core with these environment
variables:
- `SPRING_PROFILES_ACTIVE=query`, `SERVER_PORT=8093`;
- `DB_URL=jdbc:postgresql://localhost:5433/oms_replica`, plus the replica's `DB_USER` and
  `DB_PASSWORD`.

`oms-core/.env`, imported from the working directory, points `DB_URL` at the primary; environment
variables outrank it. Its `KAFKA_ENABLED=true` only fills placeholders, so the profile's
`kafka.enabled: false` still holds.
- A query instance started on the primary by mistake can't write.
- But its health is `DOWN` (`no-subscription`).

Exporting `KAFKA_ENABLED=true` as a real environment variable would bind `kafka.enabled`, and
`QueryProfileGuard` refuses to start.

The developer cockpit's Monitoring view checks the services listed under `monitoring.services` in the root
`cockpit.yaml`. It leaves out Keycloak, `oms-query`, `kafka-exporter` and `alert-sink`.

## Smoke tests

`pwsh -File oms-core/scripts/lgtm-smoke-test.ps1` checks that telemetry flows end to end
(exit 0 when every check passes).

`pwsh -File oms-core/scripts/query-service-smoke-test.ps1` checks the query service: `oms-query` healthy on 8093, an order sent to oms-core readable there within 10 s, its command API absent (404), its metrics in Mimir under `service_name="oms-query"`, and that its API needs a bearer token while health does not (exit 0 when every check passes).

`pwsh -File oms-core/scripts/auth-smoke-test.ps1` checks authentication across the stack: an order created with a dev-tools token arrives in a new streaming subscription's snapshot, which oms-streaming-service read from oms-core with the subscriber's token (the dev-tools token, sent as RSocket bearer metadata); the same subscription without a token is refused.

`node oms-core/scripts/two-instance-smoke-test.mjs` checks the profile `two-instances`: both instances healthy, exactly one relay leader, a create accepted by each, command partitions on both, and both orders `FILLED` (exit 0 when every check passes).

The PowerShell scripts get their tokens from `oms-core/scripts/OmsAuth.psm1` (`Get-OmsAuthHeader`).
