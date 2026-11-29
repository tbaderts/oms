---
type: operations
title: Observability
description: How OMS services report traces, metrics and logs over OTLP to Grafana Alloy, which forwards them to Tempo, Mimir and Loki. Covers the provisioned Grafana dashboards, the OMS business, SLA, outbox and dead-letter metrics, log correlation fields, and the LGTM smoke test.
tags: [operations, observability, opentelemetry, grafana, loki, tempo, mimir, alloy, metrics, sla]
verified:
  - by: openwiki/0.5.1
    at: 2026-11-28T15:24:01.330Z
sources:
  - id: openwiki-source-b79fbbd921df689b4bbdc82f
    resource: repo://docker-compose.yml
  - id: openwiki-source-45f2696d938d871cbccb70fb
    resource: repo://oms-core/alloy-config.alloy
  - id: openwiki-source-05a3227b0feffaabdfda7b5f
    resource: repo://oms-core/grafana/provisioning/dashboards/oms.yml
  - id: openwiki-source-4b3fcba687e0030897fcdf03
    resource: repo://oms-core/grafana/provisioning/datasources/oms.yml
  - id: openwiki-source-159453e81fdd633cea19b311
    resource: repo://oms-core/scripts/lgtm-smoke-test.ps1
  - id: openwiki-source-5861a4821cff3141e4eb1b7f
    resource: repo://oms-core/src/main/java/org/example/oms/config/OpenTelemetryLogging.java
  - id: openwiki-source-cad56731240833b4947a46e3
    resource: repo://oms-core/src/main/java/org/example/oms/service/metrics/OrderFlowMetrics.java
  - id: openwiki-source-b30a236b6ed6b7a8135c0928
    resource: repo://oms-core/src/main/java/org/example/oms/service/sla/OrderSlaRecorder.java
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-7aba454d07964f671ebec02d
    resource: repo://oms-core/src/main/resources/logback-spring.xml
  - id: openwiki-source-049040575333feb05410510e
    resource: repo://oms-core/src/test/java/org/example/oms/integration/GrafanaDashboardsTest.java
generated: { by: "claude-code", at: "2026-11-28T15:24:01.330Z" }
---

# Observability

The local stack runs the **Grafana LGTM** set, with **Grafana Alloy** as the only telemetry agent
(SPEC-0031/0032/0033):

```text
oms-core, streaming-service, exchange-simulator, price-service
   | OTLP/HTTP  (traces, metrics, logs)
   v
 Alloy :4317 gRPC / :4318 HTTP  -- batch -->  Tempo  (traces, OTLP gRPC tempo:4317)
                                          -->  Mimir  (metrics, http://mimir:9009/otlp)
                                          -->  Loki   (logs, http://loki:3100/otlp)
 Alloy also tails stdout of the other compose containers  -->  Loki
                                       Grafana :3000 reads all three
```

**Nothing scrapes `/actuator/prometheus` any more.** The endpoint still exists for ad-hoc looks.
Everything is pushed over OTLP.

## Turning telemetry on

Spring Boot's OTLP exporters are off unless `OTLP_EXPORT_ENABLED=true`:

| Variable | Default | Compose value |
|---|---|---|
| `OTLP_EXPORT_ENABLED` | false | true |
| `OTLP_ENDPOINT` | `http://localhost:4318` | `http://alloy:4318` |
| `TRACING_SAMPLING_PROBABILITY` | 0.1 | 1.0 |
| `DEPLOYMENT_ENVIRONMENT` | local | compose |

oms-core sends traces to `/v1/traces`, logs to `/v1/logs`, and metrics to `/v1/metrics` with a 15 s
step. Resource attributes are `service.name=oms-core`, `service.namespace=oms` and
`deployment.environment`. Every Loki stream, Tempo trace and Mimir series is therefore labelled
`service_name` (`oms-core`, `oms-exchange-simulator`, …). Mimir series also carry
`job="oms/<service>"`.

Tracing spans:

- Kafka listener containers and templates have observation enabled, so a consumer span continues
  the producer's trace from the record headers.
- `@Observed` spans wrap the processors (`oms.order-create-processor.process`,
  `oms.execution-processor.process`) and the orchestrator (`task.orchestrator.execute`).

## Logs

`logback-spring.xml` attaches two appenders:

- Spring Boot's **console** appender.
- An **`OTEL`** appender, `OpenTelemetryAppender`, which exports every record over OTLP with the MDC
  as attributes and the trace context attached.

`config/OpenTelemetryLogging` connects that appender to the SDK Spring Boot creates, which Boot does
not do by itself, and replays records logged before startup finished.

The console pattern's correlation block is
`[app,traceId,spanId,commandId,correlationId]`. `CommandListener` puts `commandId` and
`correlationId` into the MDC for each Kafka command. See
[Command Intake and Dispatch](../oms-core/command-processing.md).

Alloy also discovers compose containers through the Docker socket and ships their **stdout** to Loki.
It **drops** `oms-core`, `streaming-service` and `exchange-simulator`, because those already send
their logs over OTLP and would otherwise appear twice. `price-service` also has OTLP enabled but is
not in the drop rule, so its lines can arrive in Loki both ways.

## Grafana

- URL `http://localhost:3000`. Admin password `$GF_SECURITY_ADMIN_PASSWORD`, default `secret`.
- Datasources Mimir, Loki and Tempo are provisioned from `oms-core/grafana/provisioning/datasources`,
  with trace→log and trace→metric links.
- Dashboards (SPEC-0038) are provisioned **read-only** (`allowUiUpdates: false`) into the **OMS**
  folder from `oms-core/grafana/dashboards/*.json`:
  - **OMS Overview** (`oms-overview`):
    - order events/s, orders by state, fills/s and filled quantity/s by side;
    - commands consumed/s, order SLA latency p99;
    - outbox pending, stuck and oldest age;
    - end of day over the last 24 h, oms-core warnings and errors.
  - **OMS Services** (`oms-services`): per-service health and JVM/HTTP views.
- To change a dashboard, edit the JSON in the repo. Edits made in the UI are refused.
- The **Grafana MCP server** (`grafana-mcp`, `http://localhost:8096/mcp`, registered as `grafana` in
  `.mcp.json`) lets AI assistants query Grafana and draft dashboards. To keep a draft, export its JSON
  into `oms-core/grafana/dashboards/`.
- The `GrafanaDashboardsTest` integration test checks the dashboards' queries against the metrics
  oms-core really exports.

## oms-core metrics

Micrometer names use dots. In Mimir/Prometheus they appear with underscores and unit suffixes, for
example `oms_order_events_total`.

### Order flow

`OrderFlowMetrics` (SPEC-0038). Recorded **after commit**, so rolled-back changes never show. All
series are pre-registered at 0.

| Metric | Labels | Meaning |
|---|---|---|
| `oms.order.events` | `event` | Order events appended |
| `oms.orders.by_state` | `state` | Orders currently in each state (gauge) |
| `oms.executions.quantity` | `side` | Filled quantity |

### SLA latencies

`OrderSlaRecorder` stamps four checkpoints on each order, named after FIX `TrdRegTimestamps` (tag
770), and records the latencies between them:

| Checkpoint | Meaning |
|---|---|
| `orderReceivedTime` (770=2 TimeIn) | Command crossed the OMS boundary: REST receipt or Kafka delivery |
| `ackTime` | Validated, responsibility assumed |
| `marketSendTime` (770=3 TimeOut) | Released downstream |
| `marketAckTime` (770=4 BrokerReceipt) | Venue acknowledged (`OrderAcceptCmd`) |

| Timer | From → to | Whose time |
|---|---|---|
| `oms.order.time_to_ack` | received → ack | the client-facing promise |
| `oms.order.oms_processing_time` | received → market send | ours alone |
| `oms.order.market_round_trip` | market send → market ack | the broker or venue |
| `oms.order.time_to_market` | received → market ack | the headline number |

The checkpoints are new fields. `transactTime` changes on every event, and `sendingTime` is on the
counterparty's clock, so neither is a valid start point. The timers carry a `leg` tag for when order
routing starts filling it in. Today nothing populates it.

### Commands, outbox, Kafka, jobs

| Metric | Source |
|---|---|
| `oms.commands.consumed{type,outcome}` | Kafka command outcomes: applied / refused / failed |
| `oms.command_log.write_failures` | Audit rows that could not be written |
| `oms.outbox.pending`, `oms.outbox.stuck`, `oms.outbox.oldest.age`, `oms.outbox.drains` | [Transactional Outbox](../oms-core/outbox-and-kafka-publishing.md) |
| `kafka.dead.letters{service,topic,side,exception}`, `kafka.dead.letters.failed` | [Kafka Error Policy](../integrations/kafka-error-policy-and-dead-letters.md) |
| `oms.event_log.inconsistent`, `oms.event_log.gaps`, `oms.event_log.sampled` | [Event Log reconciler](../oms-core/event-log-and-versioning.md) |
| `oms.end-of-day.orders{step}`, `oms.end-of-day.failures{step}` | [End of day](../oms-core/order-and-execution-flows.md) |
| `oms.retention.failures` | [Retention](../oms-core/persistence-and-archiving.md) |

Leadership also has metrics and a health group, `/actuator/health/leadership`.

## Other UIs

| URL | What |
|---|---|
| `http://localhost:12345` | Alloy UI and readiness |
| `http://localhost:9009/prometheus` | Mimir Prometheus API |
| `http://localhost:3100` | Loki |
| `http://localhost:3200` | Tempo (API only; OTLP arrives in-network from Alloy) |

## Smoke test

```powershell
powershell -File oms-core/scripts/lgtm-smoke-test.ps1 [-AdminPassword <password>]
```

The script checks the acceptance criteria of SPEC-0032, SPEC-0033 and SPEC-0038 against the running
stack: image versions, datasources, OTLP data from each service, dashboards and their queries, and
the Grafana MCP server. It prints PASS or FAIL per criterion and exits 0 only if all pass.

Related: [Local Stack and Configuration](local-stack-and-configuration.md).
