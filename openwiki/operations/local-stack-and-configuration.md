---
type: operations
title: Local Stack and Configuration
description: How to run the OMS locally from the root docker-compose.yml or host-native with bootRun. Covers which images need a prebuilt jar, every service's ports, env files and volumes, sign-in, and the oms-core settings and feature flags (Kafka, tokens, replica, time limits, end of day, retention, partitions, OTLP).
tags: [operations, docker-compose, configuration, environment, ports, local-development]
sources:
  - id: openwiki-source-b79fbbd921df689b4bbdc82f
    resource: repo://docker-compose.yml
  - id: openwiki-source-888b9b2c1757605adebe4953
    resource: repo://oms-core/Dockerfile
  - id: openwiki-source-975cd2e3f836b6b04c03080b
    resource: repo://oms-core/src/main/java/org/omslab/core/config/WebConfig.java
  - id: openwiki-source-7473cbbcdbbd6cb6987dba45
    resource: repo://oms-core/src/main/resources/application-dev.yml
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-97a9d6505ddd5bc5e5b5eeed
    resource: repo://oms-ui/Dockerfile
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
---

# Local Stack and Configuration

All runtime infrastructure lives in one file, the root `docker-compose.yml`. There are no per-module
compose files and no Kubernetes manifests. Every container joins the `app-net` network.

## Starting it

```bash
# 1. Build the jars. Most service images copy build/libs/*-SNAPSHOT.jar; they do not compile.
./gradlew bootJarAll            # or buildAll, which also runs tests

# 2. Start everything
docker compose up -d

# Rebuild one service after a code change
(cd oms-core && ./gradlew bootJar) && docker compose up -d --build oms-core
```

The `Dockerfile`s of oms-core, oms-streaming-service, oms-exchange-simulator and oms-price-service
copy a **prebuilt jar** into a JRE image. If the jar is stale, the container runs stale code.
**oms-ui** is the exception. It builds inside Docker (`./gradlew bootJar`, which also builds the
React app) and gets oms-contracts through the compose `additional_contexts`.

### Two oms-core instances

`docker compose --profile two-instances up -d` adds `oms-core-2` on port 8095 (SPEC-0144). Both instances
share the partitions of the command topic and compete for the relay and scheduler roles.
`node oms-core/scripts/two-instance-smoke-test.mjs` checks the pair.

## Services and ports

| Compose service | Host port(s) | Notes |
|---|---|---|
| `oms-core` | 8090 | env file `oms-core/.env`, overridden in compose for in-network hostnames; replica on |
| `oms-core-2` | 8095 | A second instance, only with the profile `two-instances` |
| `oms-query` | 8093 | Same `oms-core:latest` image, `SPRING_PROFILES_ACTIVE=query`, reads `postgres-replica`. **No env file on purpose**: `oms-core/.env` sets `KAFKA_ENABLED=true`, which `QueryProfileGuard` refuses. Restarts until oms-core has migrated the replica's schema |
| `streaming-service` | 8092 HTTP, 7000 RSocket WS | env file `oms-streaming-service/.env`; `OMS_CORE_URL=http://oms-core:8090` |
| `exchange-simulator` | 8094 | `SIMULATOR_FILL_MODEL` (random; `fixed` for load runs), `SIMULATOR_FILL_SLICES` (1), `SIMULATOR_FILL_DELAY` (0ms), `SIMULATOR_PRICE_SERVICE_URL` |
| `oms-ui` | 8080 | `OMS_API_BASE_URL`, `OMS_STREAMING_URL`, `OMS_UI_SESSION_ID`, `PRICE_SERVICE_URL`, `OMS_AUTH_AUTHORITY`, `OMS_AUTH_CLIENT_ID` |
| `keycloak` | 8180 | Keycloak 26.8.4, the development identity provider. Imports the realm `oms` from `oms-core/keycloak/oms-realm.json` |
| `price-service` | 8098 | `ALPHAVANTAGE_API_KEY` from the root `.env`; data in volume `price-data` (`/data`) |
| `broker` | 9092 (host), 29092 (in-network), 9101 JMX | Confluent `cp-kafka` 7.9.11 in KRaft mode (broker + controller) |
| `kafka-exporter` | none | Consumer lag and topic metrics for Alloy |
| `schema-registry` | 8081 | |
| `control-center` | 9021 | Confluent Control Center |
| `postgres` | 5432 | PostgreSQL 18.7, `wal_level=logical` for the replica, volume `postgres` |
| `postgres-replica` | 5433 | Archive replica, database `oms_replica`, volume `postgres-replica` |
| `pgadmin` | `${PGADMIN_PORT:-5050}` | |
| `grafana` | 3000 | admin password `${GF_SECURITY_ADMIN_PASSWORD:-secret}` |
| `grafana-mcp` | 127.0.0.1:8096 | Grafana MCP server, bound to localhost only |
| `alert-sink` | none | Receives Grafana's alert notifications and writes them to its log |
| `loki` 3100, `mimir` 9009, `tempo` 3200, `alloy` 4317/4318/12345 | | See [Observability](observability.md) |

The browser-facing UI settings (`OMS_API_BASE_URL=http://localhost:8090`,
`OMS_STREAMING_URL=ws://localhost:7000/trade-blotter/stream`) point at **host** ports, because the
SPA in the browser calls oms-core and the streaming service directly. oms-core therefore sets
`CORS_ALLOWED_ORIGINS=http://localhost:8080,http://localhost:3000`, for the UI and its dev server.

**Mission Control** is not part of the compose stack. It runs on the host at `http://127.0.0.1:8099`; see
[Mission Control and Developer Tools](../tools/mission-control-and-dev-tools.md).

## Signing in

oms-core, `oms-query` and the streaming service accept only calls with a token from the `keycloak`
service (SPEC-0097). They share the `x-auth-resource-server-env` anchor: the issuer is the URL the browser
sees, `http://localhost:8180/realms/oms`, and the signing keys are read inside the network.

Sign in to the UI as `trader-1` to enter orders or as `ops-1` for the operator views. Scripts use the
service accounts of the realm. See [Security and Entitlements](../oms-core/security-and-entitlements.md).
`oms-core/scripts/auth-smoke-test.ps1` checks the setup.

All Spring services share the `x-otlp-env` anchor:

- `OTLP_EXPORT_ENABLED=true`
- `OTLP_ENDPOINT=http://alloy:4318`
- `TRACING_SAMPLING_PROBABILITY=1.0`
- `DEPLOYMENT_ENVIRONMENT=compose`

## Env files and secrets

- `oms-core/.env` and `oms-streaming-service/.env` are **committed** and target **host-native**
  runs. Compose loads them and then overrides the hostnames.
- `oms-core/src/main/resources/application.yml` imports `optional:file:.env[.properties]`, so a
  host-native `bootRun` from `oms-core/` picks up its `.env`.
- The **root** `.env` is git-ignored and holds local secrets, notably `ALPHAVANTAGE_API_KEY` for the
  price service. Without the key, quotes fall back to end-of-day closes. See
  [Price Service](../services/price-service.md).
- Default database passwords are `changeme`. Override them with `POSTGRES_PASSWORD`,
  `REPLICA_DB_PASSWORD` and `DB_PASSWORD`.
- The passwords and client secrets of the development realm have defaults in `docker-compose.yml`. Set
  `OMS_DEV_USER_PASSWORD`, `OMS_DEV_OPS_PASSWORD`, `KEYCLOAK_ADMIN_PASSWORD` and the `OMS_*_SECRET`
  variables in the root `.env` to change them.
- Compose sets `OMS_COMMAND_PAYLOAD_LOG=DEBUG`, so oms-core logs every command as JSON, ready to send
  again (SPEC-0141). This writes client data to the log: use it for local runs only.

## The query profile

`SPRING_PROFILES_ACTIVE=query` (`application-query.yml`, SPEC-0021) turns oms-core into the read-only
query service: no Kafka, no Liquibase, no scheduled jobs, no command or admin endpoints, and every
database session read-only. `QueryProfileGuard` fails startup if an environment variable overrides
one of those switches. Its own settings:

| Variable (default) | Effect |
|---|---|
| `OMS_QUERY_MAX_REPLICATION_LAG` (PT30S) | Health goes DOWN above this lag |
| `OMS_QUERY_STREAM_SILENCE_LIMIT` (PT2M) | How long a caught-up subscription may go without hearing from the primary and still count as idle, not lagging |
| `REPLICA_SUBSCRIPTION` (oms_history) | The subscription health checks for |

Smoke test: `pwsh oms-core/scripts/query-service-smoke-test.ps1`. See
[oms-core Components](../oms-core/components.md) and
[Persistence and Archiving](../oms-core/persistence-and-archiving.md).

## Host-native runs

```bash
docker compose up -d postgres postgres-replica broker schema-registry alloy keycloak price-service   # what you need
cd oms-core && ./gradlew bootRun                                              # http://localhost:8090
```

Host-native oms-core runs with the defaults in `application.yml`. Notably **`KAFKA_ENABLED=false`**,
so there is no command listener and no outbox relay. Rows stay staged in the outbox. Set it to `true`
in `oms-core/.env` or the environment when Kafka is up. OTLP export is off unless
`OTLP_EXPORT_ENABLED=true`. API calls need a token, so Keycloak must run. Without the price service, MARKET
orders are refused.

The `dev` profile (`application-dev.yml`) is for throwaway experiments only:

- Liquibase is **off** and Hibernate uses `ddl-auto: create-drop`. It drops the schema on shutdown.
  `oms.instrument-sync.enabled` is also `false` in this profile (SPEC-0182).
- Health details are always shown, and tracing samples every request.

## oms-core configuration reference

All of these are set in `application.yml` and can be overridden by environment variable.

| Area | Variable (default) | Effect |
|---|---|---|
| HTTP | `SERVER_PORT` (8090) | |
| Database | `DB_URL` (`jdbc:postgresql://localhost:5432/postgres`), `DB_USER`, `DB_PASSWORD` | Hikari pool of 8–32 connections |
| Time limits | `DB_LOCK_TIMEOUT_MS` (3000), `DB_STATEMENT_TIMEOUT_MS` (30000), `DB_IDLE_IN_TRANSACTION_TIMEOUT_MS` (60000), `DB_CONNECTION_TIMEOUT_MS` (5000) | Bounds on every database wait (SPEC-0136). `DB_URL` may not carry `options` |
| Tokens | `OMS_AUTH_ISSUER_URI`, `OMS_AUTH_JWK_SET_URI`, `OMS_AUTH_AUDIENCE` (oms-core), `OMS_SECURITY_ROLES_CLAIM`, `OMS_SECURITY_ACCOUNTS_CLAIM` | See [Security and Entitlements](../oms-core/security-and-entitlements.md) |
| Pre-trade limits | `OMS_PRICE_SERVICE_URL` (http://localhost:8098), `OMS_PRICE_SERVICE_CIRCUIT_FAILURES` (5), `OMS_PRICE_SERVICE_CIRCUIT_OPEN_FOR` (30s) | See [Validation, Limits and Calendar](../oms-core/validation-limits-and-calendar.md) |
| Kafka | `KAFKA_ENABLED` (false), `KAFKA_BROKERS` (localhost:9092), `REGISTRY_URL` (localhost:8081), `KAFKA_AUTO_REGISTER_SCHEMAS` (false) | Listener, relay and decoder exist only when enabled |
| Topics | `ORDER_TOPIC` (oms_orders), `EXECUTION_TOPIC` (oms_executions), `ORDER_EXECUTION_TOPIC` (oms_order_executions), `COMMAND_TOPIC` (commands), `KAFKA_TOPIC_PARTITIONS` (6), `KAFKA_TOPIC_REPLICATION_FACTOR` (1) | See [Transactional Outbox](../oms-core/outbox-and-kafka-publishing.md) |
| Error policy | `KAFKA_RETRY_FOR` (PT2M), `KAFKA_RETRY_INITIAL` (PT0.5S), `KAFKA_RETRY_MAX` (PT30S) | See [Kafka Error Policy](../integrations/kafka-error-policy-and-dead-letters.md) |
| Outbox | `OUTBOX_POLL_INTERVAL_MS` (200), `OUTBOX_BATCH_SIZE` (500), `OUTBOX_MAX_ATTEMPTS` (50), `OUTBOX_DRAIN_TIMEOUT_MS` (30000) | |
| End of day | `OMS_END_OF_DAY_ENABLED` (true), `OMS_END_OF_DAY_TIME` (17:00), `OMS_END_OF_DAY_ZONE` (America/New_York), `OMS_GTD_POLL_INTERVAL_MS` (60000) | See [Order Lifecycle](../oms-core/order-and-execution-flows.md) |
| Replica | `REPLICA_ENABLED` (false), `REPLICA_DB_URL`, `REPLICA_DB_USER`, `REPLICA_DB_PASSWORD`, `REPLICA_PRIMARY_CONNINFO`, `REPLICA_SUBSCRIPTION` (oms_history), `REPLICA_HEARTBEAT_INTERVAL_MS` (1000) | See [Persistence](../oms-core/persistence-and-archiving.md) |
| Event-log check | `OMS_RECONCILIATION_COVERAGE_LOOKBACK` (1h), `OMS_RECONCILIATION_COVERAGE_OVERLAP` (2m), `OMS_RECONCILIATION_COVERAGE_WINDOW` (10m) | See [Event Log and Versioning](../oms-core/event-log-and-versioning.md) |
| Partitions | `OMS_PARTITIONS_ENABLED` (true), `OMS_PARTITIONS_MONTHS_AHEAD` (2), `OMS_PARTITIONS_INTERVAL_MS` (3600000) | |
| Retention | `OMS_RETENTION_ENABLED` (true), `OMS_RETENTION_CLOSED_ORDER_DAYS` (30), `OMS_RETENTION_BATCH_SIZE` (200), `OMS_RETENTION_INTERVAL_MS` (600000), `OMS_RETENTION_REQUIRE_ANALYTICS` (false) | Archives nothing without the replica |
| Telemetry | `OTLP_EXPORT_ENABLED` (false), `OTLP_ENDPOINT` (http://localhost:4318), `TRACING_SAMPLING_PROBABILITY` (0.1), `DEPLOYMENT_ENVIRONMENT` (local) | See [Observability](observability.md) |

Spring's task scheduler has 4 threads: the relay's poll, reconciliation, partition maintenance,
retention, the replication heartbeat and the instrument sync share it, so a long reconciliation,
retention or sync run must not delay the relay's fallback poll or the heartbeat (which the query
service would read as lag). `management.observations.annotations.enabled` is on, so the processors'
`@Observed` annotations produce spans and timers, and the pipeline, task, outbox publish, outbox
dwell and processor timers publish histogram buckets for percentiles (SPEC-0082).

In compose, `SPRING_APPLICATION_JSON` adds the simulated venue `XSIM` as a venue that trades every day, so
the smoke scripts and load runs work at any hour.

When you set `OMS_END_OF_DAY_TIME` in YAML, quote it. Unquoted `16:30` is read as a base-60 number.

## Useful URLs

| URL | What |
|---|---|
| http://localhost:8090/swagger-ui.html | oms-core OpenAPI UI |
| http://localhost:8090/actuator/health, `/actuator/health/leadership` | Health, and which singleton roles this instance holds |
| http://localhost:8090/actuator/metrics, `/actuator/projections` | Metrics, projection rebuild; need the role `oms-ops` |
| http://localhost:8093/api/query/**, `/actuator/health/replica` | Read-only query service and its replication lag |
| http://localhost:8080 | OMS UI |
| http://localhost:8180 | Keycloak admin console |
| http://localhost:9021 | Confluent Control Center |
| http://localhost:3000 | Grafana |

Related: [Quickstart](../quickstart.md), [System Overview](../architecture/system-overview.md).
