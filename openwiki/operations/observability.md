---
type: operations
title: Observability
description: How OMS services report traces, metrics and logs over OTLP to Grafana Alloy, which forwards them to Tempo, Mimir and Loki. Covers the provisioned Grafana dashboards and alert rules, the OMS business, SLA, outbox and dead-letter metrics, the scraped Kafka and Postgres metrics, log correlation fields, and the smoke tests.
tags: [operations, observability, opentelemetry, grafana, loki, tempo, mimir, alloy, metrics, sla]
sources:
  - id: openwiki-source-b79fbbd921df689b4bbdc82f
    resource: repo://docker-compose.yml
  - id: openwiki-source-45f2696d938d871cbccb70fb
    resource: repo://oms-core/alloy-config.alloy
  - id: openwiki-source-132fdcaff5af4606408956f5
    resource: repo://oms-core/grafana/dashboards/oms-pipeline.json
  - id: openwiki-source-20b8c638d9556decad204fe8
    resource: repo://oms-core/grafana/provisioning/alerting/oms-contact-points.yml
  - id: openwiki-source-c9a3750d5f1ae4e06b99932b
    resource: repo://oms-core/grafana/provisioning/alerting/oms-policies.yml
  - id: openwiki-source-0bd2904b4223b27ca3c3228f
    resource: repo://oms-core/grafana/provisioning/alerting/oms-rules.yml
  - id: openwiki-source-05a3227b0feffaabdfda7b5f
    resource: repo://oms-core/grafana/provisioning/dashboards/oms.yml
  - id: openwiki-source-4b3fcba687e0030897fcdf03
    resource: repo://oms-core/grafana/provisioning/datasources/oms.yml
  - id: openwiki-source-e75de9c5e440696d97f3febc
    resource: repo://oms-core/scripts/dashboard-panel-check.ps1
  - id: openwiki-source-b8628eac26c370fc0048c48f
    resource: repo://oms-core/scripts/infrastructure-monitoring-check.ps1
  - id: openwiki-source-159453e81fdd633cea19b311
    resource: repo://oms-core/scripts/lgtm-smoke-test.ps1
  - id: openwiki-source-eb37a9299061cffa43eb5f67
    resource: repo://oms-core/src/main/java/org/omslab/core/config/OpenTelemetryLogging.java
  - id: openwiki-source-543bd642813c9fac87b75673
    resource: repo://oms-core/src/main/java/org/omslab/core/service/metrics/OrderFlowMetrics.java
  - id: openwiki-source-b1d57563af61c934aa373e5a
    resource: repo://oms-core/src/main/java/org/omslab/core/service/sla/OrderSlaRecorder.java
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-7aba454d07964f671ebec02d
    resource: repo://oms-core/src/main/resources/logback-spring.xml
  - id: openwiki-source-509fd61f817b7996b5e1d45f
    resource: repo://oms-core/src/test/java/org/omslab/core/integration/GrafanaDashboardsTest.java
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
---

# Observability

The local stack runs the **Grafana LGTM** set, with **Grafana Alloy** as the only telemetry agent
(SPEC-0031/0032/0033):

```mermaid
flowchart LR
  core["oms-core / oms-query"]:::container
  str["oms-streaming-service"]:::container
  sim["oms-exchange-simulator"]:::container
  price["oms-price-service"]:::container
  infra["infrastructure containers (Kafka, Postgres, ...)"]:::ext
  kexp["kafka-exporter :9308"]:::ext
  sink["alert-sink"]:::ext
  alloy["Alloy :4317 gRPC / :4318 HTTP"]
  tempo[("Tempo")]:::ext
  mimir[("Mimir")]:::ext
  loki[("Loki")]:::ext
  graf["Grafana :3000"]:::ext
  mcp["grafana-mcp :8096"]:::ext

  core & str & sim & price --"OTLP/HTTP: traces, metrics, logs" --> alloy
  infra --"stdout via Docker socket" --> alloy
  infra --"Kafka protocol" --> kexp
  kexp --"scraped every 15 s" --> alloy
  alloy --"OTLP gRPC tempo:4317" --> tempo
  alloy --"OTLP http://mimir:9009/otlp" --> mimir
  alloy --"OTLP http://loki:3100/otlp" --> loki
  graf --"TraceQL / PromQL / LogQL" --> tempo & mimir & loki
  mcp --"Grafana HTTP API" --> graf
  graf --"webhook: alerts" --> sink

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
```

Alloy is the only agent. The services push over OTLP. Only the infrastructure is scraped, because Kafka
and PostgreSQL do not speak OTLP: Alloy reads the `kafka-exporter` container and both databases every
15 seconds and stores the series as `service_name` `kafka`, `postgres` and `postgres-replica`
(SPEC-0133).

The services have no Prometheus endpoint (SPEC-0168). To look at one metric of a running service, use
`/actuator/metrics/<name>`; on oms-core it needs the role `oms-ops`.

## Turning telemetry on

Spring Boot's OTLP exporters are off unless `OTLP_EXPORT_ENABLED=true`:

| Variable | Default | Compose value |
|---|---|---|
| `OTLP_EXPORT_ENABLED` | false | true |
| `OTLP_ENDPOINT` | `http://localhost:4318` | `http://alloy:4318` |
| `TRACING_SAMPLING_PROBABILITY` | 0.1 | 1.0 |
| `DEPLOYMENT_ENVIRONMENT` | local | compose |

oms-core sends traces to `/v1/traces`, logs to `/v1/logs`, and metrics to `/v1/metrics` with a 15 s
step. Resource attributes are `service.name=oms-core`, `service.namespace=oms`,
`deployment.environment` and `service.instance.id`, which gives every instance its own series
(`OMS_INSTANCE_ID` overrides the host name). Every Loki stream, Tempo trace and Mimir series is therefore labelled
`service_name` (`oms-core`, `oms-exchange-simulator`, …). Mimir series also carry
`job="oms/<service>"`.

Tracing spans (SPEC-0082):

- Kafka listener containers and templates have observation enabled, so a consumer span continues
  the producer's trace from the record headers.
- Below each command's entry span (HTTP `POST /api/command/execute` or Kafka `commands process`):
  the processor's `@Observed` span (`oms.order-create-processor.process`,
  `oms.order-place-processor.process`, `oms.execution-processor.process`,
  `oms.execution-lifecycle-processor.process`, `oms.order-lifecycle-processor.process`), then
  `pipeline <name>`, then one `task <name>` span per task. See
  [Task Pipelines](../oms-core/task-pipelines-and-state-machines.md).
- Pipeline spans carry `oms.order_id`, `oms.correlation_id` and `oms.command_type`.
- The outbox relay's sends are `outbox publish <topic>` spans in the command's own trace (SPEC-0148),
  and the consumers continue it. One trace therefore runs from the command to the blotter. See
  [Outbox](../oms-core/outbox-and-kafka-publishing.md).
- The account lock and the exposure sum of the pre-trade limits are spans under `ValidateOrderTask`
  (SPEC-0116).

Find every trace of one business flow with
`{ span.oms.correlation_id = "<id>" }`. The Grafana MCP server's `search_tempo_traces` returns
nothing; search through `grafana_api_request` on
`/api/datasources/proxy/uid/oms-tempo/api/search` instead.

## Logs

`logback-spring.xml` attaches two appenders:

- Spring Boot's **console** appender.
- An **`OTEL`** appender, `OpenTelemetryAppender`, which exports every record over OTLP with the MDC
  as attributes and the trace context attached.

`config/OpenTelemetryLogging` connects that appender to the SDK Spring Boot creates, which Boot does
not do by itself, and replays records logged before startup finished.

The console pattern's correlation block is
`[app,traceId,spanId,commandId,correlationId]`. `CommandDispatcher` puts `commandId` and
`correlationId` into the MDC for each command, from REST, Kafka or the scheduler, and writes one line
with the command's outcome (SPEC-0141). See
[Command Intake and Dispatch](../oms-core/command-processing.md).

Alloy also discovers compose containers through the Docker socket and ships their **stdout** to Loki.
It **drops** `oms-core`, `streaming-service` and `exchange-simulator` (the regex in
`oms-core/alloy-config.alloy`), because those already send
their logs over OTLP and would otherwise appear twice. `price-service` and `oms-query` also have OTLP
enabled but are not in the drop rule, so their lines can arrive in Loki both ways.

## Grafana

- URL `http://localhost:3000`. Admin password `$GF_SECURITY_ADMIN_PASSWORD`, default `secret`.
- Datasources Mimir, Loki and Tempo are provisioned from `oms-core/grafana/provisioning/datasources`,
  with trace→log and trace→metric links.
- Dashboards (SPEC-0038) are provisioned **read-only** (`allowUiUpdates: false`) into the **OMS**
  folder from `oms-core/grafana/dashboards/*.json`:
  - **OMS Overview** (`oms-overview`):
    - a cockpit row with the health of each service, Kafka and both databases, and the key figures:
      orders/s, time to ack p99, outbox backlog, consumer lag, replication lag, dead letters;
    - order flow: events, states, fills, commands, SLA latency, outbox, end of day, leadership,
      event-log findings, retention, dead letters, trading-calendar coverage;
    - services: simulator, price service, streaming overflow, refused API calls, redrives.
  - **OMS Services** (`oms-services`): HTTP, JVM, CPU, Kafka consumer, log and trace views per service,
    and the DB pool.
  - **OMS Infrastructure** (`oms-infrastructure`, SPEC-0133): Kafka consumer-group lag and topics,
    Postgres connections, commits, deadlocks and size, and the replication to the archive replica.
  - **OMS Pipeline** (`oms-pipeline`, SPEC-0082): command intake (by type and outcome, HTTP, Kafka
    listener p95); pipeline runs, latency p50/p95/p99 and failure ratio; task p95, mean time per
    task, slowest tasks and failures; limit checks; processor latency and errors; outbox publish rate, p95,
    backlog, dead letters, held order trees and producer errors; DB connection pool and repository p95; and Tempo
    tables of slow, failed and recent pipelines that link to traces.
- To change a dashboard, edit the JSON in the repo. Edits made in the UI are refused.
- The **Grafana MCP server** (`grafana-mcp`, `http://localhost:8096/mcp`, registered as `grafana` in
  `.mcp.json`) lets AI assistants query Grafana and draft dashboards. To keep a draft, export its JSON
  into `oms-core/grafana/dashboards/`.
- The `GrafanaDashboardsTest` integration test checks that the four dashboards are provisioned from
  the repository and that every OMS metric they query is one that is really exported.

## Alerts

Grafana evaluates the alert rules every 30 seconds and sends notifications to the webhook contact point
`oms-webhook` (SPEC-0100). In the local stack that is the container `alert-sink`, which writes each
notification to its log (`docker logs alert-sink`). The rules are provisioned read-only from
`oms-core/grafana/provisioning/alerting/oms-rules.yml`:

| Area | Critical | Warning |
|---|---|---|
| Outbox | Parked rows; the oldest row is too old | Many rows waiting |
| Dead letters | A dead letter could not be written | Any new dead letter |
| Commands | A command-log row could not be written | Commands failing or refused more than usual |
| Consistency | Event log inconsistent; a leadership role not held exactly once | |
| Jobs | End-of-day failures | The trading calendar runs out |
| Order entry | | SLA latency; an unknown venue; missing limit data |
| Infrastructure | oms-core reports no metrics; a database is unreachable | Query replica or a consumer group lags; no streaming service reads |

What to do for each alert is in the knowledge base:
[observability.md](../../oms-knowledge-base/infrastructure/observability.md).

## oms-core metrics

Micrometer names use dots. In Mimir they appear with underscores and unit suffixes, for
example `oms_order_events_total`.

### Order flow

`OrderFlowMetrics` (SPEC-0038). Recorded **after commit**, so rolled-back changes never show. All
series are pre-registered at 0.

| Metric | Labels | Meaning |
|---|---|---|
| `oms.order.events` | `event` | Order events appended |
| `oms.orders.by_state` | `state` | Orders currently in each state (gauge). Read in one query per 15 s by the scheduler leader; other instances report no value (SPEC-0139) |
| `oms.executions.quantity` | `side` | Filled quantity |

### SLA latencies

`OrderSlaRecorder` stamps four checkpoints on each order, named after FIX `TrdRegTimestamps` (tag
770), and records latencies once the transaction has committed:

| Checkpoint | Meaning |
|---|---|
| `orderReceivedTime` (770=2 TimeIn) | Command crossed the OMS boundary: REST receipt or Kafka delivery |
| `ackTime` | Validated, responsibility assumed |
| `marketSendTime` (770=3 TimeOut) | Released downstream |
| `marketAckTime` (770=4 BrokerReceipt) | Venue acknowledged (`OrderAcceptCmd`) |

| Timer | From → to | Whose time |
|---|---|---|
| `oms.order.time_to_ack` | received → commit of the create | the client-facing promise |
| `oms.order.oms_processing_time` | received → the broker acknowledged the order's first message; not for client orders | ours alone |
| `oms.order.market_round_trip` | market send → market ack, the commit and the outbox included | mostly the broker or venue |
| `oms.order.time_to_market` | received → market ack | the headline number |

The checkpoints are new fields. `transactTime` changes on every event, and `sendingTime` is on the
counterparty's clock, so neither is a valid start point. The timers carry the tags `leg` and `venue`. The
venue is one with a trading calendar, or `OTHER`, so client input cannot create new series (SPEC-0139).

### Pipelines, tasks and publishing (SPEC-0082)

| Metric (name in Mimir) | Tags | Meaning |
|---|---|---|
| `oms.pipeline` (`oms_pipeline_*`, ms) | `oms.pipeline`, `oms.command_type`, `outcome`, `error` | One timer per pipeline run |
| `oms.task` (`oms_task_*`, ms) | `oms.pipeline`, `oms.task`, `outcome`, `error` | One timer per task run |
| `oms.outbox.publish` (`oms_outbox_publish_*`, ms) | `topic`, `oms.aggregate_type` | Send to broker acknowledgement |
| `oms.<processor>.process` | `error` | The processors' `@Observed` timers |

All of them publish histogram buckets, so dashboards can compute percentiles. Ids are never tags.

### Commands, outbox, Kafka, jobs

| Metric | Source |
|---|---|
| `oms.commands.consumed{type,outcome}` | Kafka command outcomes: applied / refused / failed |
| `oms.commands.held_keys` | Order trees held behind a dead letter (SPEC-0149) |
| `oms.command_log.write_failures` | Audit rows that could not be written |
| `oms.api.authentication.failures` | [Refused tokens](../oms-core/security-and-entitlements.md), by reason |
| `oms.pretrade.limit.refusals`, `oms.pretrade.price_service.circuit_open`, `oms.trading-calendar.*` | [Limits and calendar](../oms-core/validation-limits-and-calendar.md) |
| `oms.outbox.pending`, `oms.outbox.stuck`, `oms.outbox.oldest.age`, `oms.outbox.drains`, `oms.outbox.dwell` | [Transactional Outbox](../oms-core/outbox-and-kafka-publishing.md) |
| `kafka.dead.letters{service,topic,side,exception}`, `kafka.dead.letters.failed` | [Kafka Error Policy](../integrations/kafka-error-policy-and-dead-letters.md) |
| `oms.event_log.inconsistent`, `oms.event_log.gaps`, `oms.event_log.sampled`, `oms.event_log.covered` | [Event Log reconciler](../oms-core/event-log-and-versioning.md) |
| `oms.end-of-day.orders{step}`, `oms.end-of-day.failures{step}` | [End of day](../oms-core/order-and-execution-flows.md) |
| `oms.retention.failures` | [Retention](../oms-core/persistence-and-archiving.md) |
| `oms.replica.heartbeat.failures` (primary), `oms.query.replication.lag` (query service, ms) | [Replication lag](../oms-core/persistence-and-archiving.md) |

`oms.leadership.held` shows which instance holds each role, as does the health group
`/actuator/health/leadership`.

## Other UIs

| URL | What |
|---|---|
| `http://localhost:12345` | Alloy UI and readiness |
| `http://localhost:9009/prometheus` | Mimir's query API (PromQL) |
| `http://localhost:3100` | Loki |
| `http://localhost:3200` | Tempo (API only; OTLP arrives in-network from Alloy) |

## Smoke tests

The scripts need PowerShell (`pwsh`).

```powershell
pwsh oms-core/scripts/lgtm-smoke-test.ps1 [-AdminPassword <password>]
```

The script checks the acceptance criteria of SPEC-0032, SPEC-0033, SPEC-0038 and SPEC-0100 against the running
stack: image versions, datasources, OTLP data from each service, dashboards and their queries, and
the Grafana MCP server, and that a dead letter fires an alert that reaches `alert-sink`. Since SPEC-0082 it also checks that the processor, pipeline and task spans
and the pipeline metrics reach the stack after its test traffic, and calls the panel check. It prints
PASS or FAIL per criterion and exits 0 only if all pass.

```powershell
pwsh oms-core/scripts/dashboard-panel-check.ps1 [-Minutes 15]
```

Runs every panel query of the provisioned dashboards through Grafana over the last `-Minutes` minutes
and prints PASS, EMPTY or FAIL per panel. It strips the `or on() vector(0)` fallback from each
expression before running it, so a PASS means the metric itself has series rather than the fallback
zero. It exits 1 on any FAIL, and on any EMPTY panel that is not on its `$MayBeEmpty` list of
rare-event panels (dead letters, failures, end of day). Run it after some traffic — `lgtm-smoke-test.ps1`
calls it for that reason.

`oms-core/scripts/infrastructure-monitoring-check.ps1` checks the cockpit health tiles, broker-side
consumer lag and the Postgres and replication panels of SPEC-0133 against the running stack. It reads
the real panel queries from the dashboard JSON, stops and restarts `exchange-simulator` and
`postgres-replica` (always starting them again) to verify that a down service reads `0` rather than
empty within 120 s, that its consumer group lags on the broker while it is down, and that the
`OMS database unreachable` alert fires for `postgres-replica` and reaches `alert-sink`. Run it in a
quiet window (no load run, no other session's verify); oms-core's API needs a bearer token, which the
script fetches via its `OmsAuth` module.

`oms-core/scripts/instrumentation-overhead.ps1` measures what the instrumentation costs: p99 of
`oms_order_oms_processing_time` over a run of `OrderCreateCmd`s, compared with a baseline
(SPEC-0082 AC-8).

Related: [Local Stack and Configuration](local-stack-and-configuration.md).
