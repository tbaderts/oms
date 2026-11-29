# Proposal — SPEC-0082: Deepen oms-core OpenTelemetry instrumentation and dashboards

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The ticket goal asks for detailed, end-to-end visibility of oms-core's internal processing:
pipelines, performance, errors and bottlenecks. It should come through OpenTelemetry into the
Grafana LGTM stack, with better dashboards. oms-core is first; the other services follow later.

The LGTM stack exists (SPEC-0031/32/33), and so do two dashboards (SPEC-0038). The live stack
shows that the pipeline itself is mostly invisible. On 2026-11-29 we queried it through the
`grafana` MCP server, which is configured (`.mcp.json` → `http://localhost:8096/mcp`), connected
and healthy. It sees the three datasources `oms-mimir`, `oms-loki` and `oms-tempo` and both
dashboards:

- **Traces stop at the entry span.** A test order sent on 2026-11-29 (`ORD-e0abc8df…`) produced
  three kinds of oms-core trace:
  - `http post /api/command/execute`: one span of 269 ms, with no child spans;
  - Kafka `commands process` spans of 35 ms and 66 ms, with no child spans;
  - `oms_orders send` spans from the outbox relay.

  Kafka hops do continue a trace across services, as
  [Observability](../../../oms-knowledge-base/infrastructure/observability.md) says: one trace
  runs from oms-core through the exchange simulator and back. Inside oms-core, though, nothing
  shows which processor, pipeline task, database call or outbox write took the time. No
  oms-core span has ever been marked as an error. Only the logs, which carry the trace id, tell
  what happened inside.
- **The MCP server's trace search is unreliable.** The `grafana` MCP tool `search_tempo_traces`
  returned no results for queries that Tempo's API and Grafana's datasource proxy both answer.
  Fetching a trace by id works. Agents should search traces through `grafana_api_request` on
  the Tempo datasource proxy instead.
- **`@Observed` is inert.** The command processors, `MessagePublisher` and
  `TaskOrchestrator.execute` are annotated with `@Observed`. Nothing enables annotation
  observations, though, and Mimir has no `oms_order_create_processor_process`,
  `task_orchestrator_execute` or similar series. We cannot see which task of a pipeline costs
  time or fails.
- **No per-stage view.** `TaskOrchestrator` measures each pipeline's duration and reports it only
  in a log line. No metric records time or outcome per pipeline or per task.
- **Unused metrics.** Mimir already receives `oms_dead_letters`, `oms_leadership_held`,
  `oms_event_log_*`, `oms_retention_*`, `oms_command_log_write_failures`, `hikaricp_*`,
  `spring_data_repository_invocations_*`, `spring_kafka_listener_*`, `spring_kafka_template_*` and
  `kafka_producer_*`. No dashboard shows them, so connection-pool, repository, publish and
  dead-letter bottlenecks are invisible.
- **The outbox breaks the trace.** A business flow (command → order events → outbox → Kafka →
  exchange simulator → execution back) spans several traces, and nothing ties them together in
  Tempo.

If nothing changes, a slow or failing order can be diagnosed only by reading logs. Then
[NFR-007](../../../oms-knowledge-base/capabilities/non-functional-requirements/NFR-007-observability.md)
and [UC-013 Monitor latency](../../../oms-knowledge-base/capabilities/use-cases/UC-013-monitor-latency.md)
stay unmet beyond the four SLA histograms. The bottleneck question stays unanswerable before
any performance work.

## What Changes

- Below the existing entry span of every processed command (the HTTP `POST
  /api/command/execute` server span or the Kafka `commands process` span), oms-core emits a
  processor span, a pipeline span and one child span per orchestrator task. Failures mark the
  span as an error and record the exception.
- Pipeline spans carry the business identifiers `oms.order_id`, `oms.correlation_id`,
  `oms.command_type` and `oms.pipeline` as span attributes. Spans are high-cardinality-safe
  where metrics are not, so this lets TraceQL find every trace of one business flow, including
  the outbox relay's publish trace.
- New **pipeline metrics**, with low-cardinality tags only: duration and outcome per pipeline,
  and duration and outcome per task. The `@Observed` timers already declared on the processors and
  publisher start working.
- A new provisioned Grafana dashboard **"OMS Pipeline"** (`oms-pipeline`), in the OMS folder from
  `oms-core/grafana/dashboards/`. It shows command intake, per-pipeline and per-task throughput,
  latency (p50/p95/p99) and error rate, the slowest tasks, and the outbox and publish stage.
  It also shows the Kafka listener and template timings, dead letters, the DB connection pool
  and repository latency, and links to example traces (exemplars or a Tempo table).
- The existing **OMS Overview** and **OMS Services** dashboards get the currently unused health
  signals: dead letters, leadership, event-log reconciliation, retention, command-log
  failures and the DB pool. Every panel in all three dashboards queries series that exist.
- `lgtm-smoke-test.ps1` checks that the new spans and metrics reach the live stack after its
  test traffic.
- Knowledge base: `infrastructure/observability.md` and
  `architecture/patterns/logging-and-tracing.md` describe the new spans, attributes, metrics and
  dashboard. `infrastructure/observability.md` also records the trace-search workaround for the
  MCP server.

No breaking changes. No API, Avro or topic change is intended.

## Scope

### In scope

- oms-core tracing and metrics for command intake, the order pipelines and their tasks, the
  outbox relay and publishing, and failures.
- Making the existing `@Observed` annotations effective, and adding pipeline and task spans
  under both entry points (HTTP and Kafka).
- The new OMS Pipeline dashboard, and gap-filling on the two existing dashboards.
- The live-stack smoke test, and the knowledge-base pages named above.

### Out of scope

- Instrumenting oms-streaming-service, oms-exchange-simulator and oms-price-service. That comes
  in follow-up tickets that reuse this ticket's conventions (attribute names, metric names,
  dashboard layout).
- Fixing the `grafana` MCP server's `search_tempo_traces` tool. It is an upstream image, so this
  ticket only documents the workaround.
- Grafana alert rules and notification routing (separate ticket once the signals exist).
- Continuous profiling (Pyroscope), changing Tempo/Loki/Mimir retention, and production sampling
  policy (the 0.1 default stays).
- Changing order semantics, contracts or topics.

## Acceptance Criteria

- **AC-1** — Given oms-core with tracing enabled and an in-test span exporter, when a valid
  `OrderCreateCmd` is posted to `POST /api/command/execute`, and separately when an
  `ExecutionCreateCmd` is consumed from the `commands` topic, then for each:
  - the exported spans share one trace id;
  - under the entry span (HTTP server span or Kafka consumer span) they include a processor span,
    a pipeline span named after the pipeline, and one child span per task the orchestrator ran;
  - the pipeline span carries `oms.order_id`, `oms.correlation_id` and `oms.command_type`.
- **AC-2** — Given the same setup, when a command is consumed whose pipeline task fails (for
  example a validation rejection or an illegal state transition), then the failing task's span
  and the pipeline span have status ERROR, the task span records the exception type, and the
  remaining spans still close.
- **AC-3** — Given oms-core's meter registry, when one successful and one failing command have
  been processed, then a per-pipeline timer and a per-task timer exist, tagged with pipeline and
  task name and `outcome=success|failure`, with counts 1/1 for the matching tags. The processor
  `@Observed` timers (for example `oms.order-create-processor.process`) are also registered.
- **AC-4** — Given oms-core's meter registry after AC-3's traffic, when every `oms.*` and
  `task.*` meter's tags are listed, then no tag key is an order, client-order, execution,
  correlation or command id, and no tag has more distinct values than the number of pipelines,
  tasks, command types, outcomes or exception classes that exist (cardinality guard).
- **AC-5** — Given an order is created and its events are drained by `OutboxRelay`, when Tempo
  (or the in-test exporter) is searched for `oms.correlation_id` of that order, then both the
  command-processing trace and the relay's publish trace are returned. The publish trace contains
  a Kafka producer span for the order-event topic.
- **AC-6** — Given the compose stack is running, when `lgtm-smoke-test.ps1` has sent its test
  traffic, then it asserts, and exits 0 only if all hold:
  - Tempo returns an oms-core trace in which a pipeline span is a descendant of a Kafka consumer
    span, and one in which it is a descendant of the HTTP command span;
  - Mimir returns non-empty series for the per-pipeline and per-task timers;
  - Grafana lists the dashboard `oms-pipeline` in the OMS folder.
- **AC-7** — Given the compose stack after the smoke-test traffic, when every panel query of
  `oms-overview`, `oms-services` and `oms-pipeline` is executed against its datasource for the
  last 15 minutes, then none fails, and every panel bound to a metric that the traffic produces
  returns at least one series. A script reports it per panel and exits non-zero on any failure.
- **AC-8** — Given oms-core under a fixed local load (500 NewOrderSingle commands through the
  compose stack, sampling 1.0), when p99 of `oms_order_oms_processing_time` is compared between
  runs without and with this ticket's instrumentation, then the instrumented p99 is no more than
  10% or 2 ms higher, whichever is larger. The measured numbers are recorded as verification
  evidence.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none intended. If the design chooses to carry trace context through the outbox, it is an additive nullable column with a Liquibase migration, decided in design |
| Events / Kafka topics | none to payloads. Kafka record headers may gain W3C `traceparent` (additive, ignored by consumers that do not read it) |
| Consumers (oms-ui, downstream) | none |
| Knowledge base | `infrastructure/observability.md`, `architecture/patterns/logging-and-tracing.md`, `capabilities/non-functional-requirements/NFR-007-observability.md` (status of the tracing ACs), `CLAUDE.md` Monitoring section (new dashboard and metric names) |

## Open Questions

- [resolved] Is the Grafana MCP server configured and usable? → Yes, with one defect. `grafana-mcp`
  runs in compose on `:8096` and is registered as `grafana` in `.mcp.json`. On 2026-11-29 it
  answered datasource, dashboard, PromQL, LogQL and trace-by-id requests. Its
  `search_tempo_traces` returns nothing; use `grafana_api_request` on
  `/api/datasources/proxy/uid/oms-tempo/api/search` instead. It is used for the analysis above
  and for drafting dashboards. Kept dashboards are exported to `oms-core/grafana/dashboards/`.
- [resolved] Which services are covered? → assumption: oms-core only in this ticket (the goal's
  own "focus on oms-core first"). Other services get follow-up tickets that reuse the attribute
  and metric naming fixed in this ticket's design.
- [resolved] How is a business flow followed across the outbox, which starts a new trace? →
  assumption: span attribute `oms.correlation_id` on every pipeline and relay span, so TraceQL
  finds them all (AC-5). Whether to also add a span link by carrying `traceparent` in the outbox
  row is a design decision. It is reversible and additive.
- [resolved] Are business ids allowed as labels? → assumption: on spans yes, on metrics never
  (AC-4), to keep Mimir cardinality bounded.
- [deferred] Alert rules on the new signals → safe to defer: dashboards and metrics come first,
  and alerting is a separate, additive ticket.
- [deferred] Instrumentation overhead in production at sampling 0.1 → safe to defer: AC-8 bounds
  the worst case (sampling 1.0) locally, and production sampling is unchanged.
