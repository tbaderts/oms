# oms-streaming-service

**Live orders and fills for the blotter.** oms-ui subscribes over RSocket. The service first sends a
snapshot read from the oms-core query API, then streams the changes oms-core publishes to Kafka.
Each subscription is filtered and limited to the accounts the subscriber may see.

| | |
| --- | --- |
| HTTP port | `8092` |
| RSocket | WebSocket on `7000`, path `/trade-blotter/stream` |
| Stack | Java 25, Spring Boot 4.1 (WebFlux, RSocket), Reactor Kafka, Avro |
| Talks to | Kafka + Schema Registry, the oms-core query API, Keycloak (token keys) |
| Package | `org.omslab.streaming` |

## Purpose

A trader's blotter needs the current orders now and every change after that, without polling. This
service joins the two sources for each subscriber:

- the **snapshot**, what the database holds at that moment, read through the oms-core query API;
- the **live stream** from the Kafka topics `oms_orders` and `oms_executions`.

It holds no order state of its own and keeps nothing between subscriptions. Every snapshot is read
fresh, so the service can be restarted or scaled without migrating any data.

## Architecture

![oms-streaming-service architecture](docs/images/streaming-architecture.svg)

- **RSocket server.** It runs over WebSocket on port 7000. `RSocketSecurityConfig` validates the
  bearer token sent in each stream request's metadata. It uses the same issuer, keys and audience as
  oms-core.
- **`TradeBlotterController`** serves the routes `orders.stream`, `executions.stream` and `health`.
- **`KafkaEventStreamProvider`** builds one stream per subscriber:
  - it reads the snapshot through `OmsQueryClient`, forwarding the subscriber's own token, so
    oms-core returns only rows that subscriber may see. It reads each page on from the last row's id, so orders that
    change meanwhile hide no other;
  - it then sends a `SNAPSHOT_END` marker carrying the number of rows that matched the filter;
  - after that it passes on the live Kafka events that match the filter and fall in the accounts of
    the token's `oms_accounts` claim (`*` means every account);
  - when a row it sent stops matching the filter, it sends a `LEAVE` event with the row's id and version only.
    `FilteredRows` remembers which rows were sent. Without a filter there is no such event.
- **Deduplication.** Order events carry the order's `version`. A live event at
  or below the version the snapshot showed is dropped, because the snapshot already reflects it.
  Fills are compared by `orderVersion` per `orderId` and `execId` in the same way.
- **Backpressure.** Live events a subscriber has not yet requested wait in a buffer of at most
  10,000 per subscriber (`SUBSCRIBER_MAX_PENDING`). Past that the stream ends with an error, and
  the blotter subscribes again by itself, from a fresh snapshot.
- **Kafka consumers** decode Avro through the Schema Registry and use the shared
  [Kafka error policy](../oms-kafka-errors/). Retryable failures back off; anything else goes to
  `<topic>.oms-streaming-service.DLT`.

## Core features

- **Snapshot then live**, with no gap and no duplicates at the handover.
- **Filters** in the query API's format, applied to the snapshot and the live stream alike (see
  below). `snapshotLimit` caps the snapshot, and `includeSnapshot: false` subscribes to live
  events only.
- **Per-subscriber entitlement.** Snapshot rows come from oms-core already entitled, and live events
  are filtered by account.
- **Field metadata** for the blotter's column and filter builders:
  `GET /trade-blotter/metadata`, `/metadata/orders` and `/metadata/executions`.
- **Observability.** Traces, metrics and logs over OTLP to Grafana Alloy, labelled
  `service_name="oms-streaming-service"`.

### Filters

A subscription carries a `StreamFilter` as its data:

```json
{
  "logicalOperator": "AND",
  "filters": [
    {"field": "symbol", "operator": "EQ", "value": "INTC"},
    {"field": "side", "operator": "EQ", "value": "BUY"},
    {"field": "price", "operator": "BETWEEN", "value": "30", "value2": "50"}
  ],
  "includeSnapshot": true
}
```

| Operator | Meaning |
| --- | --- |
| `EQ` | Equal; a text exactly, upper and lower case included |
| `LIKE` | Contains, ignoring case; for text fields |
| `GT`, `GTE`, `LT`, `LTE` | Comparisons; for numbers and times |
| `BETWEEN` | From `value` to `value2`, both included; for numbers and times. Either may be empty |
| `IN` | One of the values in `value`, separated by commas (`NEW,UNACK,LIVE`); for enum fields |

All conditions must hold; there is no `OR`. A condition means exactly what it means in oms-core's search, which
answers the snapshot: `FilterCasesTest` runs the same cases as oms-core, from oms-contracts.

The fields you can filter on (`FilterFields`):

| | Orders | Executions |
| --- | --- | --- |
| Text | `orderId`, `rootOrderId`, `parentOrderId`, `clOrdId`, `account`, `symbol`, `securityId` | `execId`, `orderId`, `rootOrderId`, `symbol`, `securityId`, `execType`, `lastMkt` |
| Number | `price`, `orderQty`, `cashOrderQty` | `lastQty`, `lastPx`, `cumQty`, `leavesQty`, `avgPx` |
| Time (ISO-8601) | `sendingTime`, `transactTime`, `expireTime` | `transactTime` |
| Enum | `side`, `ordType`, `state`, `cancelState` | `status` |

Any other filter is refused: the stream ends with the RSocket error code `0x301` (other failures: `0x201`) and a text such as
`Filter not accepted: orderQty LIKE "10": operator not available for this field`.

## Run

The service needs Kafka, the Schema Registry, Keycloak and oms-core. The repository root
`docker-compose.yml` starts all of them:

```bash
cd ..
./gradlew bootJarAll                                      # first: the images copy the jars
docker compose up -d --build                              # everything
(cd oms-streaming-service && ./gradlew bootJar)           # before a rebuild: the new jar
docker compose up -d --build streaming-service            # rebuild only this service
```

To run it on the host, with the rest of the stack running:

```bash
./gradlew bootRun
./gradlew test        # unit tests
```

**Deploy oms-core before this service.** The snapshot needs query API 3.6.0 (SPEC-0173). With an older oms-core, a
snapshot of more than 500 rows ends with "oms-core does not support reading on by id; deploy it first".

### Trying a stream

[`rsc`](https://github.com/making/rsc) is a command-line RSocket client, and the repository keeps a
copy in `tools/rsc-0.9.1.jar`. Every stream needs a bearer token; the `oms-dev-tools` client is
entitled to every account:

```bash
TOKEN=$(curl -s -u oms-dev-tools:dev-tools-secret -d grant_type=client_credentials \
  http://localhost:8180/realms/oms/protocol/openid-connect/token | jq -r .access_token)

# INTC orders, snapshot first
java -jar tools/rsc-0.9.1.jar --stream --authBearer "$TOKEN" --route orders.stream \
  --dataMimeType application/json \
  --data '{"filters":[{"field":"symbol","operator":"EQ","value":"INTC"}],"includeSnapshot":true}' \
  ws://localhost:7000/trade-blotter/stream

# all fills, live only
java -jar tools/rsc-0.9.1.jar --stream --authBearer "$TOKEN" --route executions.stream \
  --dataMimeType application/json --data '{"includeSnapshot":false}' \
  ws://localhost:7000/trade-blotter/stream

# health (no token)
java -jar tools/rsc-0.9.1.jar --request --route health ws://localhost:7000/trade-blotter/stream
```

- **PowerShell:** get the token with `Import-Module .\oms-core\scripts\OmsAuth.psm1; $token = Get-OmsToken`.
  Escape the JSON quotes as `\"`.
- **Mime type:** always pass `--dataMimeType application/json`, or the filter is not parsed.

In JavaScript, oms-ui's `RSocketStreamingService` is the reference client.

## Configuration

| Variable | Default | Purpose |
| --- | --- | --- |
| `SERVER_PORT` | `8092` | HTTP port (metadata, actuator) |
| `KAFKA_BROKERS` | `localhost:9092` | Bootstrap servers |
| `SCHEMA_REGISTRY_URL` | `http://localhost:8081` | Schema Registry |
| `ORDER_TOPIC` / `EXECUTION_TOPIC` | `oms_orders` / `oms_executions` | Topics consumed |
| `OMS_CORE_URL` | `http://localhost:8090` | oms-core, for snapshots |
| `OMS_AUTH_ISSUER_URI` | `http://localhost:8180/realms/oms` | Token issuer |
| `OMS_AUTH_JWK_SET_URI` | the issuer's `/protocol/openid-connect/certs` | Signing keys |
| `OMS_AUTH_AUDIENCE` | `oms-core` | Required audience |
| `OMS_SECURITY_ACCOUNTS_CLAIM` | `oms_accounts` | Claim listing the subscriber's accounts |
| `SUBSCRIBER_MAX_PENDING` | `10000` | Pending live events per subscriber before its stream ends |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:3000,http://localhost:5173,http://localhost:8080` | Origins allowed for the REST endpoints |
| `KAFKA_RETRY_FOR` | `PT2M` | How long a retryable failure is retried before dead-lettering |
| `KAFKA_ENABLED` | `true` | Test seam only: `false` without a stream provider of its own refuses to start (no mock mode) |
| `OTLP_EXPORT_ENABLED` / `OTLP_ENDPOINT` | `false` / `http://localhost:4318` | OTLP export to Alloy |

**Several instances** may run on one Kafka. Each start has a consumer group of its own, so every instance reads every
event; there is no setting for the group. Until an instance reads both topics it is not ready, its container shows as unhealthy, and it refuses subscriptions
([how it works](../oms-knowledge-base/architecture/context/streaming-service.md#several-instances-spec-0176)).

The RSocket port (`7000`) and path (`/trade-blotter/stream`) are set in `application.yml`. Kafka is
required. `KAFKA_ENABLED` (default `true`) exists so that tests can supply their own stream provider.
With `KAFKA_ENABLED=false` and no provider, the service refuses to start and says that it needs
Kafka. There is no mock mode, and compose always runs the service with Kafka.

## Endpoints

| Endpoint | Kind | Purpose |
| --- | --- | --- |
| `orders.stream` | RSocket request-stream | Orders: snapshot, `SNAPSHOT_END`, then live (token required) |
| `executions.stream` | RSocket request-stream | Fills, the same way (token required) |
| `health` | RSocket request-response | Liveness, no token |
| `GET /trade-blotter/metadata[/orders\|/executions]` | HTTP | Field metadata |
| `GET /trade-blotter/status` | HTTP | Service status |
| `GET /actuator/health` | HTTP | Health |
| `GET /actuator/health/readiness` | HTTP | 200 once this instance reads both live topics, 503 before |

## Further reading

- [Streaming service in the system context](../oms-knowledge-base/architecture/context/streaming-service.md)
- [Real-time streaming](../oms-knowledge-base/capabilities/real-time-streaming.md)
- [Kafka messaging patterns](../oms-knowledge-base/architecture/patterns/kafka-messaging.md)
