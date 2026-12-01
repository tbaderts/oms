# Design — SPEC-0082: Deepen oms-core OpenTelemetry instrumentation and dashboards

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

oms-core already produces telemetry, and it reaches Alloy, Tempo, Loki and Mimir over OTLP
(SPEC-0033). The stack was probed on 2026-11-29 with one test order (`ORD-e0abc8df…`, trace
`ca293e07…`).

**Entry spans exist; nothing sits below them.**
- `CommandController` (`oms-core/src/main/java/org/example/oms/api/CommandController.java`)
  produces an `http post /api/command/execute` server span through Boot's
  `ServerHttpObservationFilter`.
- `CommandListener` (`.../oms/config/CommandListener.java`) runs inside the listener
  container's `commands process` span. `KafkaConsumerConfig` enables observation on the
  container, and `KafkaProducerConfig` on the template.
- Neither kind of span has children. In the probe the HTTP span ran 269 ms and the consumer spans
  35 ms and 66 ms.

**The processors call one orchestrator.** Each of the three processors calls
`TaskOrchestrator.execute(pipeline, context)`
(`oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java`):
- `OrderCreateCommandProcessor`, pipeline `OrderCreationPipeline`;
- `ExecutionCommandProcessor`, pipeline `ExecutionProcessingPipeline`;
- `OrderLifecycleCommandProcessor`, pipeline `OrderLifecyclePipeline`.

The orchestrator times the pipeline only for a log line. `executeTask` catches every task
exception and returns `TaskResult.failed(...)`, so a task failure never propagates. Tasks also
fail without an exception, through `TaskResult.failed(name, message)`, as `ValidateOrderTask` and
`SetOrderStateTask` do. All three processors use one context class, `OrderTaskContext`
(`.../oms/model/OrderTaskContext.java`), which carries `order`, `command` (with
`correlationId`), `generatedOrderId` and metadata `commandType`.

**`@Observed` is inert.** `@Observed` sits on the three processors' `process` methods, on
`MessagePublisher.publishAsync(message, record)` and on `TaskOrchestrator.execute`, but
`management.observations.annotations.enabled` is not set. Without it Boot creates no
`ObservedAspect`, so Mimir has none of those timers. `aspectjweaver` 1.9.25.1 is already on the
runtime classpath, as a transitive dependency.

**The outbox starts new traces.** `OrderEventAppender` stages the outbox rows in three
`OutboxMessage.builder()` calls: order event, execution event and projection. `OutboxRelay`
drains them on its own threads, chaining `MessagePublisher.publishAsync` per aggregate on the
producer callbacks. Each `oms_orders send` span is therefore the root of its own trace.
`outbox` (entity `OutboxMessage`) has `order_id` but no correlation id. `order_events.correlation_id` exists
(changelog 016).

**Metrics.** These custom metrics exist: `OrderFlowMetrics`, `OrderSlaRecorder`,
`OutboxRelay`, `DeadLetterMetrics`, `LeadershipMetrics`, `EventLogReconciler`, `RetentionJob`,
`PartitionMaintenance`, `CommandLogWriter`. Boot also gives `hikaricp_*`,
`spring_data_repository_invocations_*`, `spring_kafka_listener_*`, `spring_kafka_template_*` and
`kafka_producer_*`. Dashboards `oms-overview.json` and `oms-services.json` (SPEC-0038) use
about half of them.

**Read:**
- `oms-knowledge-base/architecture/patterns/logging-and-tracing.md`
- `oms-knowledge-base/infrastructure/observability.md`
- `oms-knowledge-base/capabilities/non-functional-requirements/NFR-007-observability.md`
- `oms-knowledge-base/framework/task-orchestrator.md`
- `oms-core/src/test/java/org/example/oms/integration/OtlpExportIntegrationTest.java`, the closest
  existing test of tracing
- `AbstractKafkaPostgresIntegrationTest`
- `oms-core/scripts/lgtm-smoke-test.ps1`

**Closest examples:**
- `OrderSlaRecorder` and `DeadLetterMetrics` show how a component owns its meters with
  low-cardinality tags.
- `KafkaConsumerConfig` shows how observation is switched on.
- `OtlpExportIntegrationTest` shows a tracing integration test.

## Approach

```mermaid
sequenceDiagram
  participant E as Entry span (HTTP server / Kafka "commands process")
  participant P as Processor (@Observed, now active)
  participant O as TaskOrchestrator
  participant T as Task n
  E->>P: process(cmd)
  P->>O: execute(pipeline, ctx)
  O->>O: Observation "oms.pipeline" (span "pipeline OrderCreationPipeline")
  loop each task reached
    O->>T: Observation "oms.task" (span "task ValidateOrderTask")
    T-->>O: TaskResult (failed → observation.error)
  end
  O-->>P: PipelineResult (outcome, error)
  Note over E,T: one trace; ids on the pipeline span
  participant R as OutboxRelay → MessagePublisher
  R->>R: Observation "oms.outbox.publish" (oms.order_id, oms.correlation_id)
  R->>R: KafkaTemplate send span (child)
```

1. **Turn `@Observed` on.** In `application.yml`, set
   `management.observations.annotations.enabled: true`. The processor timers and spans start
   working: `oms.order-create-processor.process`, `oms.execution-processor.process` and
   `oms.order-lifecycle-processor.process`. Remove `@Observed` from `TaskOrchestrator.execute`,
   which step 2 replaces with programmatic observations. Also remove it from
   `MessagePublisher.publishAsync(message, record)`, which step 4 replaces.

2. **Pipeline and task observations in `TaskOrchestrator`.**
   - Constructor injection of `ObservationRegistry`. A second, no-arg constructor passes
     `ObservationRegistry.NOOP` so `TaskOrchestratorTest` keeps working; the injecting
     constructor carries `@Autowired`.
   - `execute` wraps the pipeline in `Observation.createNotStarted("oms.pipeline", registry)`,
     with contextual name `"pipeline " + pipeline.getName()` and low-cardinality
     `oms.pipeline=<name>`.
   - `executeTask` wraps each task reached, skipped ones included, in an `oms.task` child
     observation. Its contextual name is `"task " + taskName`, and its low-cardinality keys are
     `oms.pipeline` and `oms.task=<taskName>`.
   - Each observation is opened in scope, so the task observation is a child of the pipeline
     observation, which is a child of the processor's.
   - At stop, every observation gets `outcome`, the lowercase of the `TaskResult.Status`:
     `success`, `failure`, `skipped` or `warning`. For the pipeline it is `success` or
     `failure`.
   - On a failed task, `observation.error(t)` gets the exception from
     `TaskResult.getException()`. If there is none, it gets a new `TaskFailureException(taskName,
     message)`, a nested `RuntimeException` with no stack trace (writableStackTrace=false). The
     pipeline observation gets the same throwable when the pipeline fails. The OTel bridge then
     sets span status ERROR and records the `exception.type` and `exception.message` event, and
     the meter handler adds tag `error=<simple class name>`.
   - `PipelineResult` and `TaskResult` keep their values and log lines, so the change is
     behaviour-neutral.
   - Before stop, the pipeline observation reads the context's attributes from two new methods
     on `TaskContext`, both returning an empty `Map` by default:
     - `lowCardinalityObservationKeys()`;
     - `highCardinalityObservationKeys()`.
   - `OrderTaskContext` overrides them:
     - low: `oms.command_type` = metadata `commandType`, falling back to
       `command.getClass().getSimpleName()`;
     - high: `oms.order_id` (`order.getOrderId()` or `generatedOrderId`) and
       `oms.correlation_id` (`command.getCorrelationId()`), each only when non-null.

     The orchestrator stays OMS-agnostic, and only bounded values ever become metric tags.

3. **Histograms.** Under `management.metrics.distribution.percentiles-histogram`, set
   `oms.pipeline`, `oms.task`, `oms.outbox.publish` and the three processor names to `true`, so
   Mimir receives `_bucket` series (OTLP explicit-bucket histograms, as the SLA timers do now).
   The default bucket range (1 ms to 30 s) is kept; see the implementation change under
   Alternatives & Decisions.

4. **The outbox publish span.**
   - Changelog `021-outbox-correlation-id.yaml` adds a nullable `outbox.correlation_id
     varchar(255)`.
   - `OutboxMessage` gains `correlationId`.
   - `OrderEventAppender` sets it from the command (`command != null ? command.getCorrelationId()
     : null`) in the order-event and execution-event builders. Projection rows
     (`StagedMessage`) leave it null, because they have no command.
   - `MessagePublisher.publishAsync(message, record)` wraps the `KafkaTemplate.send` in
     `Observation "oms.outbox.publish"`, with contextual name `"outbox publish " + topic`:
     - low-cardinality: `topic`, `oms.aggregate_type`;
     - high-cardinality: `oms.order_id`, `oms.correlation_id`, `oms.aggregate_id`.
   - The observation is stopped when the returned future completes, and an exceptional
     completion calls `observation.error(...)`. The template's `<topic> send` span opens inside
     the observation scope, so it becomes the child.
   - It is a new trace per send, as now. The ids on it are what joins the flow (AC-5).

5. **Dashboards** (JSON in `oms-core/grafana/dashboards/`, provisioned read-only into the OMS
   folder).
   - **New `oms-pipeline.json`** (uid `oms-pipeline`, title "OMS Pipeline", tags `oms`,
     `spec-0082`), with these rows:
     - **Intake:** commands/s by type and outcome (`oms_commands_consumed`); HTTP command
       requests/s and p95 (`http_server_requests_*{uri="/api/command/execute"}`); Kafka
       listener p95 (`spring_kafka_listener_bucket`).
     - **Pipelines:** runs/s by `oms_pipeline` and `outcome` (`oms_pipeline_count`); p50, p95
       and p99 by pipeline; failure ratio by pipeline.
     - **Tasks:** p95 by `oms_task`; a "slowest tasks" table of `topk(10, …)` of p95; failures/s
       by task and `error`; a bar gauge of mean time per task (`rate(_sum)/rate(_count)`), to
       spot the bottleneck.
     - **Processors:** p95 of the three `oms_*_processor_process` timers.
     - **Publish:** outbox publish rate, p95 and errors by `topic` (`oms_outbox_publish_*`);
       Kafka template p95 (`spring_kafka_template_bucket`); outbox pending and oldest age;
       dead letters/s by topic (`kafka_dead_letters`); producer record errors
       (`kafka_producer_record_error_total`).
     - **Database:** Hikari active, pending and max; connection-acquire p95; repository p95 by
       `repository` and `method` (`spring_data_repository_invocations_bucket`).
     - **Traces:** three Tempo table panels for oms-core. Slow pipelines:
       `{resource.service.name="oms-core" && span.oms.pipeline != nil && duration > 100ms}`.
       Failed: `{resource.service.name="oms-core" && status=error}`. Recent pipelines:
       `{span.oms.pipeline != nil}`.
   - **`oms-overview.json`** gets a new "Health" row:
     - dead letters/s (`kafka_dead_letters`; later moved to OMS Pipeline only, see below);
     - leadership held (`oms_leadership_held`);
     - event-log gaps and inconsistencies (`oms_event_log_gaps`, `oms_event_log_inconsistent`);
     - command-log write failures (`oms_command_log_write_failures`);
     - retention archived and eligible (`oms_retention_archived`, `oms_retention_eligible`).
   - **`oms-services.json`** gets per-`$service_name` DB pool panels (`hikaricp_connections_*`)
     and Kafka producer record errors/s. Both use `or on() vector(0)`, as the existing lag panel
     does, so services without them show 0 instead of an error.
   - Each dashboard is drafted against the live stack through the `grafana` MCP server, then
     exported to the JSON file.

6. **Live checks.**
   - **`oms-core/scripts/dashboard-panel-check.ps1`** (new, AC-7):
     - reads each of the three JSON files and runs each panel target through Grafana's
       `POST /api/ds/query`, or the Tempo datasource proxy `/api/search` for TraceQL targets,
       over the last 15 minutes;
     - prints `PASS`, `EMPTY` or `FAIL` per panel;
     - exits 1 on any `FAIL`, or on any `EMPTY` panel whose title is not in the script's
       `$MayBeEmpty` list. That list holds signals that need a rare event: dead letters,
       failures, end of day, retention, event-log gaps and inconsistencies, producer errors, and
       "Failed pipelines".
   - **`lgtm-smoke-test.ps1`** gets a SPEC-0082 section (AC-6), run after the S33 traffic:
     - TraceQL `{ name = "http post /api/command/execute" } >> { span.oms.pipeline != nil }`;
     - TraceQL `{ resource.service.name="oms-core" && span.messaging.operation="process" } >>
       { span.oms.pipeline != nil }`;
     - non-empty `oms_pipeline_count` and `oms_task_count` in Mimir;
     - the `oms-pipeline` dashboard in the OMS folder;
     - the result of `dashboard-panel-check.ps1`.
   - **`oms-core/scripts/instrumentation-overhead.ps1`** (new, AC-8):
     - sends N=500 `OrderCreateCmd` over HTTP;
     - waits for the outbox to drain;
     - reads `histogram_quantile(0.99, sum by (le) (increase(oms_order_oms_processing_time_bucket
       {service_name="oms-core"}[<window>])))` from Mimir over the run window;
     - prints p99 and the window.

     It runs once on the current build, as the baseline before any code change, and once after.

What Changes (proposal) → where:

| Proposal bullet | Where |
|---|---|
| Processor, pipeline and task spans below the entry span; errors | Approach 1, 2 |
| Business ids on pipeline spans, flow joinable across the outbox | Approach 2, 4 |
| Per-pipeline and per-task metrics; `@Observed` timers active | Approach 1, 2, 3 |
| New OMS Pipeline dashboard | Approach 5 |
| Unused signals on OMS Overview and OMS Services; every panel has series | Approach 5, 6 |
| Smoke test checks the new spans and metrics | Approach 6 |
| Knowledge base and MCP workaround | Knowledge Base Updates |

## Contract Changes

None. No OpenAPI or Avro change. Kafka records already carry W3C `traceparent` headers through the
template observation; that is unchanged.

## Data & Persistence

New changelog `oms-core/src/main/resources/db/changelog/021-outbox-correlation-id.yaml`, included
last in `db.changelog-master.yaml`:

```yaml
databaseChangeLog:
  - changeSet:
      id: 021-outbox-correlation-id
      author: oms
      comment: >
        The correlation id of the command that staged the row (SPEC-0082), so the relay's publish
        span carries it and one business flow can be found across the outbox in Tempo.
      changes:
        - addColumn:
            tableName: outbox
            columns:
              - column:
                  name: correlation_id
                  type: varchar(255)
                  constraints:
                    nullable: true
```

- Entity: `OutboxMessage` gains `@Column(name = "correlation_id") private String correlationId;`.
  `ddl-auto: validate` stays satisfied.
- No index. The column is only read for the row being published.
- No backfill. Rows pending at deploy publish without it, as today.
- Rollback: drop the column. Nothing reads it except the span attribute.
- No change to `txNr`, unique constraints or other tables.

## Events & Messaging

- `order_events`: unchanged. No new event types and no change to what is appended.
- Outbox: same messages, topics and payloads. Rows gain `correlation_id` (above), which is not
  part of any payload.
- Publishing still happens only in `OutboxRelay` → `MessagePublisher`. The observation wraps the
  existing `KafkaTemplate.send` and changes neither its arguments nor its future's outcome.
- Consumer idempotency, ordering and the error policy are unchanged.

## Domain, State & Orchestration

- No state machine transition is added or changed.
- The task pipelines keep their tasks, order and stop-on-failure behaviour. `TaskOrchestrator`
  only adds observations around the existing calls. `PipelineResult` and `TaskResult` are
  unchanged.
- No validation rule or error response changes. `TaskFailureException` is never thrown; it only
  carries the failure message to `observation.error`.

## Alternatives & Decisions

- **Decision: Micrometer Observation API in the orchestrator.**
  - Rejected: `@Observed` on `executeTask`. It is private and self-invoked, so the aspect never
    sees it, and an annotation cannot name the span after the pipeline or task.
  - Rejected: the OpenTelemetry API directly (`Tracer.spanBuilder`). It would produce spans but
    no Micrometer timers, so metrics would need separate code, and it would bypass the
    observation conventions the Kafka and HTTP spans use.
  - One observation gives the span, the timer and the error tag.
- **Decision: enable annotation observations with the Boot property** rather than declaring an
  `ObservedAspect` bean by hand. This is the supported switch and needs no code.
  `aspectjweaver` is already resolved transitively, so **no dependency is added**. If it ever
  stops being transitive, AC-3's test fails, because the processor timers would be missing.
- **Decision: business ids only as high-cardinality keys**, which become span attributes but
  never metric tags. Command type, pipeline, task, topic, outcome and error are low-cardinality.
  AC-4's guard test enforces this.
- **Decision: `correlation_id` column on `outbox`** to join the flow across the outbox.
  - Rejected: storing `traceparent` and adding a span link. It is just as much schema change,
    and TraceQL cannot search across links, so it does not meet AC-5 on its own. It also ties
    persisted data to the tracing system.
  - Rejected: looking up `order_events.correlation_id` at relay time. That is an extra query
    per published row on the hot path.
  - Rejected: relying on `oms.order_id` alone. Some rows need the correlation id, which is the
    root order for child orders (`schema.yml`: "The root order this command belongs to").
- **Decision: no JDBC-statement spans.**
  - Rejected: `datasource-micrometer` or similar. It would be a new dependency, and every
    statement would become a span, raising Tempo volume many times over.
  - Task spans already bound the database time per task (`PersistOrderTask`,
    `PersistExecutionTask` and others).
  - The pool and repository panels use metrics that already exist.
- **Decision: a baseline measurement before any code change for AC-8**, rather than a runtime
  switch that turns instrumentation off. A switch would be code that exists only to be measured.
- **Decision: the panel check is a PowerShell script** next to `lgtm-smoke-test.ps1`, which it
  is called from. That is the existing home of live-stack checks, so no new tooling is needed.
- **Decision: exemplars are not added.** Mimir and Grafana would need exemplar storage
  configured. The Tempo table panels give the metric → trace jump for now. This is recorded as a
  follow-up.
- **Changed during implementation: no `maximum-expected-value` override** (it was 5 s for the
  new timers).
  - Boot matches `management.metrics.distribution.*` keys by name prefix, so `oms.pipeline` also
    matched the observation handler's long-task timer `oms.pipeline.active`.
  - Micrometer's minimum for a long-task timer is 2 minutes, so the context failed to start:
    "maximumExpectedValue (5.0E9) must be equal to or greater than minimumExpectedValue
    (1.2E11)".
  - Micrometer's default timer range (1 ms to 30 s) is kept. It produces more buckets, which
    costs only series count, but it covers the range.
- **Changed during implementation: dead letters are not on OMS Overview**, only on OMS Pipeline.
  - SPEC-0038's smoke check S38-AC-5 requires every Mimir query of `oms-overview` and
    `oms-services` to return a series, with the `or on() vector(0)` fallback removed.
  - `kafka_dead_letters` (the counter `kafka.dead.letters`) exists only after a first dead letter, so an Overview panel would break
    that check. Weakening another ticket's check was rejected.
  - The other Health-row signals are registered at startup and pass.
- **Changed during implementation: the table is `outbox`**, not `outbox_message`. The entity is
  `OutboxMessage`, and changelog 020 alters `outbox`. Changelog 021 does the same.

## Risks & Mitigations

- **Span volume rises** by about 1 + n_tasks spans per command, roughly 8–12. Compose samples
  1.0, which is fine locally. Elsewhere the default is 0.1, unchanged.
- **Metric cardinality.**
  - Task, pipeline and command-type values are bounded by code, about 30 tasks × 3 pipelines.
  - `error` values are exception class names, with a few in practice.
  - AC-4's test fails the build on an id-like tag.
- **Overhead on the command path.** Observation start and stop take a few microseconds each.
  AC-8 bounds the total against a measured baseline.
- **`@Observed` on `@Transactional` processors.**
  - Both are proxy-based. The aspect order puts the observation outside or inside the
    transaction, and either is acceptable: the span covers the processor either way.
  - Self-invocation is not used on those methods.
- **The future-completing publish observation may never stop**, for example on a send that
  throws synchronously. `MessagePublisher` already turns synchronous failures into a failed
  future (`OutboxRelay.send`). The observation is stopped in a `whenComplete` attached to the
  future returned by `send`, and also in a `catch` around `send`.
- **The dashboard check is flaky on a quiet stack.** It runs after the smoke test's traffic, and
  rare-event panels are on the `$MayBeEmpty` list.
- **The MCP server's `search_tempo_traces` is broken.** Neither the scripts nor the tests use
  it. The scripts call Tempo or Grafana directly.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `PipelineTracingIntegrationTest#httpOrderCreateTracesProcessorPipelineAndTasks` | `POST /api/command/execute` `OrderCreateCmd`. The captured spans share one trace id. The HTTP server span is an ancestor of a processor span, which is an ancestor of `pipeline OrderCreationPipeline`. The pipeline span has one `task …` child per `TaskResult`. It carries `oms.order_id`, `oms.correlation_id` and `oms.command_type=OrderCreateCmd`. |
| AC-1 | integration | `PipelineTracingIntegrationTest#kafkaExecutionTracesUnderConsumerSpan` | An `ExecutionCreateCmd` on the isolated command topic for an order created above. `pipeline ExecutionProcessingPipeline` descends from the `… process` consumer span in one trace, with task children and the three attributes. |
| AC-1 | unit | `TaskOrchestratorObservationTest#pipelineAndTaskObservationsAreNested` | `RecordingObservationHandler`. The `oms.pipeline` observation is the parent of each `oms.task` observation, and the context's keys are applied. |
| AC-2 | integration | `PipelineTracingIntegrationTest#failedTaskMarksSpansAsError` | `OrderCreateCmd` without a symbol. The `task ValidateOrderTask` span and the pipeline span have status ERROR. The task span has the exception event with `exception.type` ending in `TaskFailureException`. Every span started is ended. |
| AC-2 | unit | `TaskOrchestratorObservationTest#taskExceptionIsRecordedOnObservation` | A task that throws `TaskExecutionException`, and one that returns `failed(name, msg)`. Both observations have an error set (recorded `Context#getError`), and the pipeline outcome is `failure`. |
| AC-3 | unit | `TaskOrchestratorObservationTest#timersTaggedByPipelineTaskAndOutcome` | `SimpleMeterRegistry` with `DefaultMeterObservationHandler`. After one successful and one failing pipeline, `oms.pipeline{oms.pipeline=P,outcome=success}` and `{…,outcome=failure}` each have count 1, and so does `oms.task{oms.task=…,outcome=…}`. |
| AC-3 | integration | `PipelineTracingIntegrationTest#processorAndPipelineTimersRegistered` | In the context `MeterRegistry` after the AC-1/AC-2 traffic: `oms.order-create-processor.process`, `oms.pipeline` and `oms.task` timers exist with the expected tags and counts. |
| AC-4 | integration | `PipelineTracingIntegrationTest#noIdLikeMetricTags` | Over every meter named `oms.*` or `task.*`: no tag key is in {orderId, order_id, oms.order_id, clOrdId, execId, correlationId, oms.correlation_id, commandId, …}. Each tag key's distinct-value count is ≤ the bound for its kind (pipelines 3, tasks = sum of pipeline sizes, command types 9, outcomes 4, error ≤ 10). No tag value matches `^ORD-`, a UUID or an ULID. |
| AC-5 | integration | `PipelineTracingIntegrationTest#outboxPublishSpanCarriesCorrelationId` | After the AC-1 create, posted with `correlationId=CORR-<uuid>`, the captured spans include `outbox publish <order topic>` with `oms.correlation_id=CORR-…` and `oms.order_id`, parent of a `<topic> send` producer span, in a different trace than the command span that also carries `CORR-…`. |
| AC-5 | e2e | `lgtm-smoke-test.ps1` SPEC-0082 section | Tempo search `{span.oms.correlation_id="<id>"}` returns ≥ 2 traces: the command trace and the publish trace. |
| AC-6 | e2e | `lgtm-smoke-test.ps1` SPEC-0082 section | Both structural TraceQL queries return ≥ 1 trace. `oms_pipeline_count` and `oms_task_count` are non-empty. `oms-pipeline` is in the OMS folder. Exit 0. |
| AC-7 | e2e | `dashboard-panel-check.ps1` (also called by the smoke test) | Every target of the three dashboards runs without error. No panel outside `$MayBeEmpty` is empty. Exit 0. |
| AC-8 | e2e (measurement) | `instrumentation-overhead.ps1`, baseline and after | p99 after ≤ max(baseline × 1.10, baseline + 2 ms). Both numbers go in `evidence/`. |

Test infrastructure:
- `PipelineTracingIntegrationTest extends AbstractKafkaPostgresIntegrationTest` calls
  `isolate("pipeline_tracing", "commands-pipeline-tracing")`.
- It imports a `@TestConfiguration` declaring a `CapturingSpanExporter implements SpanExporter`
  bean. Boot's OpenTelemetry auto-configuration adds every `SpanExporter` bean to its batch
  processor. The exporter keeps `SpanData` in a list with an `await(predicate, timeout)` helper.
  No new dependency: `SpanExporter` and `SpanData` are in `opentelemetry-sdk-trace`, which is
  already on the classpath.
- Properties: `TRACING_SAMPLING_PROBABILITY=1.0` and
  `management.opentelemetry.tracing.export.schedule-delay=200ms`, as in
  `OtlpExportIntegrationTest`.
- `TaskOrchestratorObservationTest` uses `ObservationRegistry.create()` with two handlers:
  - a `DefaultMeterObservationHandler` on a `SimpleMeterRegistry`;
  - a small in-test `RecordingObservationHandler`, which keeps each `Observation.Context` with its
    parent, its key values and its error.

  `micrometer-observation-test` is not needed, so the build is unchanged.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is touched. |
| P-02 | Specification before code, generated models only | n/a | No API or message change. No generated model is involved. |
| P-03 | Never edit generated code | comply | Only hand-written classes, config, dashboards and scripts change. Nothing under `build/generated*`. |
| P-04 | Contracts evolve compatibly | n/a | No OpenAPI or Avro change. |
| P-05 | Every state change is recorded in the event log | n/a | No order state change is added or altered. `OrderEventAppender` only also writes `correlation_id` on outbox rows. |
| P-06 | Kafka only through the transactional outbox | comply | Publishing stays in `OutboxRelay` → `MessagePublisher`. The observation wraps the existing send. No `KafkaTemplate` is added anywhere. |
| P-07 | Schema changes through new Liquibase changesets | comply | New `021-outbox-correlation-id.yaml`, included last. Changelogs 001–020 are untouched. The entity matches (`ddl-auto: validate`). |
| P-08 | Concurrency and idempotency are explicit | n/a | No change to `txNr`, unique keys, duplicate handling or consumer semantics. |
| P-09 | Commands and queries stay separate | n/a | Only the command path is instrumented. The query API is unchanged. |
| P-10 | State transitions go through the state machine and task pipeline | comply | Pipelines and tasks run unchanged inside the new observations. No transition is added. |
| P-11 | Layering and conventions | comply | The orchestrator stays generic (`org.example.common`). OMS-specific keys come from `OrderTaskContext`. Constructor injection; follows the `OrderSlaRecorder` and `DeadLetterMetrics` metric style. |
| P-12 | Jackson 3 only | n/a | No JSON binding code. |
| P-13 | Errors and validation follow the framework specs | comply | No error response changes. Failures are still returned as `TaskResult`s, not swallowed, and are now also recorded on observations. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Each AC maps to a test in the table. Unit and integration tests are written before the orchestrator, publisher and config changes. AC-6, AC-7 and AC-8 are proven by live-stack scripts whose output is kept as evidence. |
| P-15 | Observability | comply | This ticket is the policy's subject: spans under each entry point, Micrometer timers for pipelines, tasks and publish, and trace context unchanged across Kafka. |
| P-16 | Security | comply | No secrets. Scripts read `GF_SECURITY_ADMIN_PASSWORD` from the environment (default `secret`, as the smoke test does). Span attributes hold ids only, never payloads. |
| P-17 | Simplicity and dependencies | comply | No new dependency and no build change: `aspectjweaver` is already resolved, and the tests use the OTel SDK and Micrometer classes already on the classpath. Decisions and rejected alternatives are recorded above. |
| P-18 | Modules build standalone | comply | Only oms-core and the KB change. `./gradlew check` in oms-core. |
| P-19 | Documentation follows behaviour | comply | KB pages are listed below and updated in this ticket. No OpenWiki page is hand-edited. |

## Knowledge Base Updates

- `oms-knowledge-base/architecture/patterns/logging-and-tracing.md`:
  - a new section, "Spans inside oms-core": processor → `pipeline <name>` → `task <name>`, the
    `oms.*` span attributes, errors on spans, and the outbox publish span with
    `oms.correlation_id`;
  - the rule that ids go on spans only, never on metric tags.
- `oms-knowledge-base/infrastructure/observability.md`:
  - the new metrics (`oms_pipeline_*`, `oms_task_*`, `oms_outbox_publish_*`, the processor
    timers);
  - the OMS Pipeline dashboard, and the added Overview and Services panels;
  - `dashboard-panel-check.ps1`;
  - finding a flow by `span.oms.correlation_id`;
  - the MCP note: `search_tempo_traces` returns nothing, so use `grafana_api_request` on
    `/api/datasources/proxy/uid/oms-tempo/api/search`.
- `oms-knowledge-base/capabilities/non-functional-requirements/NFR-007-observability.md`: the
  pipeline and task tracing and metrics as met, with sources.
- `oms-knowledge-base/framework/task-orchestrator.md`: the orchestrator emits `oms.pipeline` and
  `oms.task` observations, and the outcome and error tags.
- `oms-knowledge-base/domain/model/outbox-message.md`: the `correlation_id` column.
- `CLAUDE.md` Monitoring: the third dashboard (`oms-pipeline`) and the new metric names.
