---
type: Architecture
title: "Observability"
description: "The Grafana LGTM stack of the OMS: services push traces, logs and metrics over OTLP to Grafana Alloy, which feeds Tempo, Loki and Mimir; Grafana shows the provisioned OMS dashboards and links traces to logs and metrics."
tags: [infrastructure, observability, telemetry, grafana, opentelemetry, logs, traces, metrics]
status: draft
updated: "2026-12-06T14:00:00Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-core/alloy-config.alloy"
  - resource: "repo:oms-core/grafana/dashboards/oms-overview.json"
  - resource: "repo:oms-core/grafana/dashboards/oms-services.json"
  - resource: "repo:oms-core/grafana/dashboards/oms-pipeline.json"
  - resource: "repo:oms-core/scripts/dashboard-panel-check.ps1"
  - resource: "repo:oms-core/scripts/instrumentation-overhead.ps1"
  - resource: "repo:oms-core/scripts/lgtm-smoke-test.ps1"
  - resource: "repo:oms-core/src/main/resources/application.yml"
---
# Observability

```mermaid
flowchart LR
  core[oms-core] & stream[streaming-service] & sim[exchange-simulator] -->|OTLP/HTTP 4318| alloy[Grafana Alloy]
  infra[infrastructure containers] -->|stdout via docker.sock| alloy
  alloy --> tempo[(Tempo: traces)]
  alloy --> loki[(Loki: logs)]
  alloy --> mimir[(Mimir: metrics)]
  tempo & loki & mimir --> grafana[Grafana :3000]
  agents([AI assistants]) -->|MCP| gmcp[grafana-mcp :8096] --> grafana
```

The four Java services **push** all three signals over OTLP/HTTP to Alloy when
`OTLP_EXPORT_ENABLED=true` (compose sets it). Alloy is the only agent: it forwards to Tempo, Loki and
Mimir and also ships the stdout of the infrastructure containers to Loki (the services' own logs
arrive over OTLP, not stdout). Nothing scrapes `/actuator/prometheus` any more. On oms-core and the
query service it, `/actuator/metrics` and `/actuator/projections` need a token with the role `oms-ops`
(SPEC-0098; `401` without a token, `403` without the role); `/actuator/health` and `/actuator/info`
stay open. The load suite reads `/actuator/prometheus` with an ops token: `OMS_LOAD_OPS_TOKEN` when
set, else client credentials of `OMS_LOAD_OPS_CLIENT_ID` / `OMS_LOAD_OPS_CLIENT_SECRET` (defaults
`oms-ops-dev` / `dev-ops-secret`), which it also uses for its `OrderCloseCmd` retention pass. The
developer cockpit's `scrape` tiles read oms-core's `/actuator/prometheus` without a token and so
answer `401` until the cockpit can send one (a follow-up of SPEC-0098). Every series, stream
and trace is labelled `service_name` (`oms-core`, `oms-exchange-simulator`, …); Mimir series also
carry `job="oms/<service>"`. How a service produces its telemetry:
[Logging and Tracing](../architecture/patterns/logging-and-tracing.md).

## Logs

Loki (3100). Each line carries the trace and span ids and the MDC (`commandId`, `correlationId`),
so Grafana jumps from a log line to its trace. Query by `service_name`.

## Traces

Tempo (3200, API only; OTLP arrives from Alloy inside the network). Sampling is 1.0 in compose and
0.1 by default elsewhere (`TRACING_SAMPLING_PROBABILITY`). HTTP and Kafka hops continue a trace; the
transactional outbox starts a new one, so a business flow is followed by `correlationId`.

Inside oms-core, every command's entry span (HTTP server or Kafka consumer) holds:
- a processor span;
- a `pipeline <name>` span, with `oms.order_id`, `oms.correlation_id` and `oms.command_type`;
- one `task <name>` span per task.

Failures are ERROR spans. The relay's `outbox publish <topic>` span carries the same ids. Find a
whole flow with `{ span.oms.correlation_id = "<id>" }`, and a slow task with `{ span.oms.pipeline
!= nil && duration > 100ms }`. Details:
[Logging and Tracing](../architecture/patterns/logging-and-tracing.md) (SPEC-0082).

## Metrics

Mimir (9009, Prometheus API under `/prometheus`). oms-core's order-flow metrics include
`oms_order_events{event}`, `oms_orders_by_state{state}`, `oms_executions_quantity_*{side}`, the SLA
histograms `oms_order_time_to_ack`, `oms_order_oms_processing_time`, `oms_order_market_round_trip`,
and outbox pending, stuck and oldest-age gauges ([Order SLA Monitoring](../capabilities/order-sla-monitoring.md)).

Processing metrics (SPEC-0082), all with histogram buckets:
- `oms_pipeline_*{oms_pipeline, outcome, oms_command_type, error}`: one per pipeline run;
- `oms_task_*{oms_pipeline, oms_task, outcome, error}`: one per task;
- `oms_outbox_publish_*{topic, oms_aggregate_type, error}`: one per outbox row sent;
- the processor timers `oms_order_create_processor_process_*`, `oms_execution_processor_process_*`
  and `oms_order_lifecycle_processor_process_*`.

End of day and trading calendars (SPEC-0104):
- `oms_end_of_day_orders{step, venue}` and `oms_end_of_day_failures{step, venue}`: expiries and
  closes by step (`expire`, `close`) and venue (MIC); present at 0 from startup for every configured
  venue. Dashboards that sum by `step` are unchanged;
- `oms_trading_calendar_unknown_venue_total{venue}`: orders naming a venue without a calendar, which
  fell back to the default venue (`venue` is the MIC, or `OTHER` when the value does not look like one);
- `oms_trading_calendar_coverage_days{venue}`: days of holiday data left in a venue's calendar, for
  venues with `holidays-covered-until`; an alert (SPEC-0100) should fire well before it reaches 0.

Operator redrives (SPEC-0099):
- `oms_admin_redrive_total{kind, outcome}`: one per redrive call that reaches the service; `kind` is
  `OUTBOX` or `COMMAND`, `outcome` one of `REDRIVEN`, `NOT_FOUND`, `NOT_PARKED`, `NOT_REDRIVABLE`,
  `UNAVAILABLE`, `ERROR`;
- each call also writes one `[redrive]` log line (INFO when redriven, WARN otherwise) with
  `kind`, `target` (`outbox/<id>` or `<dlt topic>/<partition>/<offset>`), `outcome` and
  `principal`, also as the attributes `redrive.kind`, `redrive.target`, `redrive.outcome` and
  `principal`. Find who redrove what in Loki with `{service_name="oms-core"} |= "[redrive]"`.

Timer values are in **milliseconds**, the OTLP registry's base unit, and so are their `le`
bounds. No metric carries an order, correlation or other id as a label.

## Dashboards

Provisioned read-only from `oms-core/grafana/dashboards/*.json` into the OMS folder:
- **OMS Overview** (`oms-overview`):
  - order events per second, orders by state, fills and filled quantity by side;
  - commands consumed, SLA latency p99, outbox health, end of day, warnings and errors;
  - health panels (SPEC-0082): leadership held, event-log gaps and inconsistencies, command-log
    write failures and retention.
- **OMS Services** (`oms-services`): per service, HTTP requests, errors and p95 latency, JVM
  memory, CPU, threads, Kafka records consumed and lag. Since SPEC-0082 also the DB connection
  pool and Kafka producer record errors.
- **OMS Pipeline** (`oms-pipeline`, SPEC-0082): what happens inside oms-core, in seven rows:
  - Intake: commands by type and outcome, HTTP command requests, Kafka listener p95;
  - Pipelines: runs, p50/p95/p99 and failure ratio per pipeline;
  - Tasks: p95 per task, mean time per task (the bottleneck), the ten slowest tasks, task
    failures by error;
  - Processors: p95 and errors;
  - Publish: outbox publish rate and p95 by topic, Kafka template, outbox backlog, dead letters,
    producer errors;
  - Database: Hikari pool, connection-acquire p95, the ten slowest repository methods;
  - Traces: slow, failed and recent pipeline traces from Tempo.

A dashboard drafted through the Grafana MCP server is kept by exporting its JSON into that folder.

**The MCP server's trace search is unreliable.** The `grafana` MCP tool `search_tempo_traces`
returned nothing on 2026-11-29 for queries that Tempo and Grafana's datasource proxy both answer.
Fetching a trace by id (`get_tempo_trace`) works. To search, call `grafana_api_request` on
`/api/datasources/proxy/uid/oms-tempo/api/search?q=<TraceQL>&start=<s>&end=<s>`.

## Checking it

`powershell -File oms-core/scripts/lgtm-smoke-test.ps1` sends traffic and checks that traces, logs and
metrics arrive (exit 0 when every check passes). Since SPEC-0082 it also checks:
- that pipeline spans sit below the HTTP and Kafka entry spans;
- that a correlation id finds the command and publish traces;
- the pipeline and task series in Mimir, and the `oms-pipeline` dashboard.

At the end it runs `oms-core/scripts/dashboard-panel-check.ps1`, which runs every panel query of
the three dashboards and fails on an error, or on an empty panel that is not on its list of
rare-event panels. `oms-core/scripts/instrumentation-overhead.ps1` measures command latency under
load (500 orders) for before-and-after comparisons. See also
[NFR-007 Observability](../capabilities/non-functional-requirements/NFR-007-observability.md).
