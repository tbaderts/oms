---
aliases: [non-functional-requirements/NFR-007-observability]
type: Requirement
title: "Observable command processing"
description: "Command processing exposes metrics and traces, and logs are structured."
tags: [non-functional, observability]
status: draft
updated: "2026-12-24T12:00:00Z"
id: "NFR-007"
priority: "should"
implementation: "partial"
capability: "/capabilities/order-sla-monitoring.md"
category: "observability"
metric: "Flows with metrics and traces"
target: "Every service reports traces, metrics and logs over OTLP, with trace context across Kafka; in oms-core every command traced below its entry span through processor, pipeline and task spans, with errors on spans and pipeline, task and outbox-publish timers (SPEC-0082), outbox gauges, SLA timers; Grafana LGTM stack (Grafana, Loki, Tempo, Mimir) with the Alloy telemetry agent in docker-compose"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-02T13:40:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-core/loki-config.yml"
  - resource: "repo:oms-core/alloy-config.alloy"
  - resource: "repo:oms-core/mimir-config.yml"
  - resource: "repo:oms-core/tempo-config.yml"
  - resource: "repo:oms-core/scripts/lgtm-smoke-test.ps1"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-rules.yml"
  - resource: "repo:oms-core/src/test/java/org/example/oms/service/sla/OrderSlaRecorderTest.java"
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/resources/logback-spring.xml"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/OpenTelemetryLogging.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/OtlpExportIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/PipelineTracingIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/config/KafkaConfig.java"
---
# Observable command processing

| Category | Metric | Target |
|---|---|---|
| observability | Flows with metrics and traces | Every service reports traces, metrics and logs over OTLP to the Alloy agent, with trace context across Kafka; in oms-core every command traced below its entry span through processor, pipeline and task spans, with errors on spans and pipeline, task and outbox-publish timers (SPEC-0082), outbox gauges, SLA timers; Grafana LGTM stack (Grafana :3000 with provisioned Mimir/Loki/Tempo datasources and trace→log/metric links, Mimir :9009, Loki :3100, Tempo 3 :3200) fed by Alloy (OTLP :4317/:4318; stdout of the infrastructure containers), all in docker-compose (SPEC-0031, SPEC-0032, SPEC-0033) |

## How the services report (SPEC-0033)

oms-core, oms-streaming-service and oms-exchange-simulator use Spring Boot's
`spring-boot-starter-opentelemetry`, configured the same way in each `application.yml`:

- **Switch and endpoint.** `OTLP_EXPORT_ENABLED` (default `false`) turns on all three exports.
  `OTLP_ENDPOINT` is the Alloy base URL: `http://alloy:4318` in docker-compose, and
  `http://localhost:4318` by default for host-native runs. Without the switch nothing is exported,
  as in every test.
- **Resource.** `service.name` is `oms-core`, `oms-streaming-service` or `oms-exchange-simulator`.
  `service.namespace` is `oms`. `deployment.environment` comes from
  `DEPLOYMENT_ENVIRONMENT` (`local` by default, `compose` in docker-compose). Loki, Tempo and Mimir
  label everything with `service_name`. Mimir promotes the three attributes to labels and also sets
  `job="oms/<service>"`.
  oms-core also sets `service.instance.id` (`OMS_INSTANCE_ID`, else the host name), which Mimir
  turns into `instance`, so each instance has its own series (SPEC-0100, for the leadership alert).
- **Traces.** Micrometer Observation, bridged to OpenTelemetry and exported over OTLP/HTTP.
  Sampling comes from `TRACING_SAMPLING_PROBABILITY`: 0.1 by default, 1.0 in dev and docker-compose.
- **Metrics.** Micrometer's OTLP registry pushes every 15 s. oms-core and the simulator keep
  `/actuator/prometheus` for local inspection; nothing scrapes it.
- **Logs.** Every record goes to the console, unchanged, and to OpenTelemetry's Logback appender
  (`logback-spring.xml`, connected by `OpenTelemetryLogging`). Each exported record carries:
  - severity, logger (as the scope) and thread;
  - the trace and span ids;
  - the MDC, for example oms-core's `commandId` and `correlationId` or the simulator's `orderId`.

  Alloy no longer
  ships these services' container stdout, so each line reaches Loki once. The knowledge server
  (kb-server, in its own repository since SPEC-0080) can export the same way when it is started with
  `OTLP_EXPORT_ENABLED=true` and `OTLP_ENDPOINT` pointing at Alloy; its `service.namespace` is
  `knowledge-server`.

**Traces across Kafka.** Every Kafka template and listener is observed:
- oms-core: the outbox and dead-letter templates and the command listener;
- the simulator: its template and listener;
- the streaming service: its two reactor-kafka receivers.

Records carry a W3C `traceparent` header. The simulator's engine thread runs each task in the
context it was submitted from, so its acks and fills continue the trace of the order message they
answer. Publishing an order therefore gives a single trace:
1. oms-core's relay publishes it;
2. the simulator receives and answers it;
3. oms-core applies the answers;
4. the streaming service receives that publication too.

The updates that step 3 produces go through the outbox again, and each starts a trace of its own,
which the simulator and the streaming service continue.

**The outbox starts a new trace.** The request or command that created an order is a separate trace
from the order's publication. The relay sends from a scheduled thread, and the outbox row does not
store the trace context.

## Processing inside oms-core (SPEC-0082)

- **Spans below the entry span.** Below the HTTP server span or the Kafka consumer span, each
  command has:
  - the processor's `@Observed` span (annotation observations are on);
  - a `pipeline <name>` span from `TaskOrchestrator`;
  - one `task <name>` span per task.
- **Ids on spans.** The pipeline span carries `oms.order_id`, `oms.correlation_id` and
  `oms.command_type`.
- **Errors.** A failed task is an ERROR span with an `exception` event, and so is its pipeline.
- **The outbox publish span.** `outbox publish <topic>` wraps the Kafka producer span and carries
  the row's ids, including its new `correlation_id` column. Searching Tempo by
  `span.oms.correlation_id` finds both halves of a flow.
- **Timers.** `oms.pipeline`, `oms.task` and `oms.outbox.publish`, plus the processor timers,
  have histogram buckets. They are tagged by pipeline, task, topic, outcome and error, never by
  an id.
- **Dashboard.** "OMS Pipeline" (`oms-pipeline`) shows them, with the connection pool,
  repository latency, publish path and trace tables. See
  [Observability](../../infrastructure/observability.md).
- **Still to cover:** the other services (oms-streaming-service, oms-exchange-simulator,
  oms-price-service) are not yet instrumented this way. Their entry spans exist; nothing sits
  below them.

## Dashboards and the Grafana MCP server (SPEC-0038)

- **Dashboards as code.** "OMS Overview" (`oms-overview`) and "OMS Services" (`oms-services`) are
  JSON files in `oms-core/grafana/dashboards`. Grafana provisions them into the **OMS** folder,
  read-only in the UI. oms-core's order-flow metrics behind them are described in
  [Order SLA Monitoring](../order-sla-monitoring.md).
- **Grafana MCP server.** The compose service `grafana-mcp` (Grafana Labs' `mcp-grafana`, streamable
  HTTP on `localhost:8096/mcp`, registered in `.mcp.json`) lets an AI assistant search and read
  dashboards, query Mimir, Loki and Tempo through Grafana, and draft dashboards. It signs in as the
  local Grafana admin.
- **Keeping a drafted dashboard.** A dashboard drafted through the MCP server or the UI lives only in
  Grafana's database. To keep it, export its JSON into `oms-core/grafana/dashboards`.

## Alerting (SPEC-0100)

Grafana alert rules, a webhook contact point and the notification policy are provisioned read-only
from `oms-core/grafana/provisioning/alerting/`: stuck outbox, outbox backlog age, dead letters and
dead-letter publish failures (all three Kafka services), replica lag, leadership, oms-core metrics
absent, SLA latency (provisional limits), trading-calendar coverage, unknown venues, pre-trade
refusals for missing reference data, consumer lag, database down (SPEC-0133), and failed and refused
commands, command-log write failures, outbox backlog size, end-of-day failures, connection-pool
timeouts and refused venue facts (SPEC-0140). Notifications go to `OMS_ALERT_WEBHOOK_URL` (compose default:
the local `alert-sink`). Rules, thresholds and runbooks:
[Observability](../../infrastructure/observability.md#alerts).

## Verification

Partial:
- **Tested in the suites:**
  - the SLA timers;
  - telemetry export in all four services, by each one's `OtlpExportIntegrationTest`: spans,
    metrics and log records reach an OTLP endpoint with the service's resource. In oms-core and
    the streaming service the consumer span is in the Kafka producer's trace, and oms-core's log
    records carry the MDC;
  - each service's `TelemetryConfigurationTest`;
  - oms-core's processing spans and timers (SPEC-0082):
    - `TaskOrchestratorObservationTest`: nesting, outcome, error and timers;
    - `PipelineTracingIntegrationTest`: the span tree under the HTTP and Kafka entry spans, error
      spans, the outbox publish span with the correlation id, and the guard against id-like
      metric tags.
- **Not verified automatically:** the outbox gauges.
- **Verified by `oms-core/scripts/lgtm-smoke-test.ps1`** (SPEC-0032, SPEC-0033):
  - the LGTM transport: compose services and image pins, readiness, Grafana datasources, OTLP
    through Alloy;
  - the services' own telemetry:
    - Mimir series by `service_name` for all four services;
    - Loki records with trace ids and no stdout copy;
    - a Tempo trace spanning oms-core and the simulator;
    - infrastructure stdout in Loki;
    - both dashboards provisioned, every Mimir query in them returning data, and the Grafana MCP
      server answering and finding them (SPEC-0038);
    - pipeline spans below both entry spans in Tempo, a flow found by correlation id, the
      pipeline and task series in Mimir, the `oms-pipeline` dashboard, and
      `dashboard-panel-check.ps1` over all three dashboards (SPEC-0082).

Policy P-15 governs logging.

## Local container monitoring (developer-cockpit, SPEC-0043)

The developer-cockpit includes a **Docker** view (Infrastructure → Docker) that surfaces local
container-level observability for the `docker-compose.yml` stack. It polls the Docker daemon via
the `docker` CLI every 5 seconds (configurable) and displays, per container: status (running,
restarting, exited, dead), health, CPU, memory, published ports, and uptime. Clicking a container
name opens a log panel showing the last 200 lines of its combined stdout/stderr. The feature is
read-only — it never starts, stops, or modifies containers. When the Docker daemon is unreachable,
the view retains the last known container list and shows a "Connection lost — retrying…" notice.

## Service monitoring (developer-cockpit, SPEC-0076)

The cockpit's **Monitoring** view checks every service of the root `docker-compose.yml` (actuator
health, HTTP status or TCP connect, as listed in `cockpit.yaml`), with a response-time sparkline,
the last 30 checks and a timeline of status changes. Its panels read the order-flow metrics from
oms-core's `/actuator/prometheus` (orders by state, order events per minute, outbox pending, stuck
and oldest age, heap and connection-pool use) and time to ACK and time to market p99 from Mimir. It
replaces the oms-core-only Monitoring view of SPEC-0053. See
[Developer Cockpit](../../tools/developer-cockpit.md#monitoring).

Capability: [order-sla-monitoring](../order-sla-monitoring.md).
