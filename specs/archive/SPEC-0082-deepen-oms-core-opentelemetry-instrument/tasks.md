# Tasks — SPEC-0082: Deepen oms-core OpenTelemetry instrumentation and dashboards

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Measure the AC-8 baseline on the current, uninstrumented build before any code change (AC-8)
  - files: oms-core/scripts/instrumentation-overhead.ps1
  - verify: `powershell -File oms-core/scripts/instrumentation-overhead.ps1 -Orders 500 -Out specs/changes/SPEC-0082-deepen-oms-core-opentelemetry-instrument/evidence/overhead-baseline.json` exits 0 and the JSON holds `p99Ms`, `orders` = 500 and the window
- [x] **T-2** Add changelog 021 for `outbox_message.correlation_id` and the field on `OutboxMessage` (AC-5)
  - files: oms-core/src/main/resources/db/changelog/021-outbox-correlation-id.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/main/java/org/example/oms/model/OutboxMessage.java
  - verify: `cd oms-core && ./gradlew test --tests '*LiquibaseMigrationIntegrationTest'` passes
- [x] **T-3** Write the failing `TaskOrchestratorObservationTest`. Then add to `TaskOrchestrator` the pipeline and task observations, the outcome and error handling and `TaskFailureException`, and the two observation-key methods on `TaskContext`, keeping the no-arg constructor (AC-1, AC-2, AC-3)
  - files: oms-core/src/test/java/org/example/common/orchestration/TaskOrchestratorObservationTest.java, oms-core/src/test/java/org/example/common/orchestration/RecordingObservationHandler.java, oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java, oms-core/src/main/java/org/example/common/orchestration/TaskContext.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.common.orchestration.*'` passes (new test and the existing `TaskOrchestratorTest`)
- [x] **T-4** Override the observation keys in `OrderTaskContext`: low-cardinality `oms.command_type`, high-cardinality `oms.order_id` and `oms.correlation_id` (AC-1, AC-4)
  - files: oms-core/src/main/java/org/example/oms/model/OrderTaskContext.java, oms-core/src/test/java/org/example/oms/model/OrderTaskContextObservationKeysTest.java
  - verify: `cd oms-core && ./gradlew test --tests '*OrderTaskContextObservationKeysTest'` passes
- [x] **T-5** Add the `CapturingSpanExporter` test harness and the `PipelineTracingIntegrationTest` skeleton, isolated to its own database and topic, with the AC-1 HTTP test failing (AC-1)
  - files: oms-core/src/test/java/org/example/oms/integration/CapturingSpanExporter.java, oms-core/src/test/java/org/example/oms/integration/PipelineTracingIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests '*PipelineTracingIntegrationTest.httpOrderCreateTracesProcessorPipelineAndTasks'` runs and fails only because no processor span exists (red step; the failure message is recorded in Notes)
- [x] **T-6** Enable annotation observations and the histograms in `application.yml` and remove `@Observed` from `TaskOrchestrator.execute`, so the HTTP and Kafka span tests go green (AC-1, AC-3)
  - files: oms-core/src/main/resources/application.yml, oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java, oms-core/src/test/java/org/example/oms/integration/PipelineTracingIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests '*PipelineTracingIntegrationTest.httpOrderCreateTracesProcessorPipelineAndTasks' --tests '*PipelineTracingIntegrationTest.kafkaExecutionTracesUnderConsumerSpan'` passes
- [x] **T-7** Write the failure-path span test and make it green (AC-2)
  - files: oms-core/src/test/java/org/example/oms/integration/PipelineTracingIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests '*PipelineTracingIntegrationTest.failedTaskMarksSpansAsError'` passes
- [x] **T-8** Write the timer-registration and cardinality-guard tests and make them green (AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/PipelineTracingIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests '*PipelineTracingIntegrationTest.processorAndPipelineTimersRegistered' --tests '*PipelineTracingIntegrationTest.noIdLikeMetricTags'` passes
- [x] **T-9** Write the failing outbox publish span test. Then set `correlationId` in `OrderEventAppender`'s order and execution outbox builders and replace `@Observed` on `MessagePublisher.publishAsync` with the `oms.outbox.publish` observation, so the test goes green (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/PipelineTracingIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java, oms-core/src/main/java/org/example/oms/service/MessagePublisher.java
  - verify: `cd oms-core && ./gradlew test --tests '*PipelineTracingIntegrationTest.outboxPublishSpanCarriesCorrelationId'` passes
- [x] **T-10** Run the full oms-core suite to catch regressions in processors, relay and the existing OTLP test (AC-1, AC-2, AC-3, AC-4, AC-5)
  - files: (none)
  - verify: `cd oms-core && ./gradlew check` passes
- [x] **T-11** Rebuild oms-core in compose. Draft the OMS Pipeline dashboard against live data through the `grafana` MCP server and export it to `oms-pipeline.json` (AC-6, AC-7)
  - files: oms-core/grafana/dashboards/oms-pipeline.json
  - verify: after `docker compose up -d --build oms-core` and test traffic, Grafana `GET /api/dashboards/uid/oms-pipeline` returns 200 with folder "OMS" and the rows Intake, Pipelines, Tasks, Processors, Publish, Database, Traces
- [x] **T-12** Add the Health row to `oms-overview.json`, and the DB pool and producer-error panels to `oms-services.json` (AC-7)
  - files: oms-core/grafana/dashboards/oms-overview.json, oms-core/grafana/dashboards/oms-services.json
  - verify: Grafana `GET /api/dashboards/uid/oms-overview` and `.../oms-services` return the new panel titles after provisioning reloads
- [x] **T-13** Write `dashboard-panel-check.ps1` with its `$MayBeEmpty` list and run it on the live stack (AC-7)
  - files: oms-core/scripts/dashboard-panel-check.ps1
  - verify: `powershell -File oms-core/scripts/dashboard-panel-check.ps1` exits 0 after test traffic, with PASS or allowed EMPTY for every panel of the three dashboards; output saved to evidence/dashboard-panel-check.txt
- [x] **T-14** Add the SPEC-0082 section to `lgtm-smoke-test.ps1`: the two structural TraceQL checks, the correlation-id search, the Mimir pipeline and task series, the dashboard in the OMS folder, and a call to the panel check (AC-5, AC-6, AC-7)
  - files: oms-core/scripts/lgtm-smoke-test.ps1
  - verify: `powershell -File oms-core/scripts/lgtm-smoke-test.ps1` exits 0 with every SPEC-0082 check PASS; output saved to evidence/lgtm-smoke-test.txt
- [x] **T-15** Measure AC-8 on the instrumented build and compare it with the baseline (AC-8)
  - files: (none)
  - verify: `powershell -File oms-core/scripts/instrumentation-overhead.ps1 -Orders 500 -Out <ticket>/evidence/overhead-after.json` exits 0 and p99 after ≤ max(baseline × 1.10, baseline + 2 ms)
- [x] **T-16** Update the knowledge base and CLAUDE.md as listed in design → Knowledge Base Updates
  - files: oms-knowledge-base/architecture/patterns/logging-and-tracing.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/capabilities/non-functional-requirements/NFR-007-observability.md, oms-knowledge-base/framework/task-orchestrator.md, oms-knowledge-base/domain/model/outbox-message.md, CLAUDE.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors
- [x] **T-17** Run spec verify
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0082` exits 0

## Notes

- T-1 runs before any oms-core change reaches the compose stack, because the baseline is the
  build running now. The overhead script is a new file, not an oms-core code change.
- T-1 result (`evidence/overhead-baseline.json`, the third run): p99 `oms_order_oms_processing_time`
  = 0.99 ms over 514 samples, and HTTP round trip p50/p95/p99 = 54.2/62.2/69.6 ms. The first two
  runs failed and are not evidence:
  - a PowerShell 5.1 array unrolling bug made the script read no result;
  - the script multiplied the ms-valued histogram by 1000. The OTLP registry's base time unit
    is milliseconds.

  Observation: the SLA metric reports under 1 ms while the command HTTP call takes about 54 ms,
  so the metric covers little of the command work. AC-8 is judged as written, and the HTTP
  round-trip comparison is reported beside it at verify.
- T-11 to T-15 need the compose stack, with oms-core rebuilt from the working tree.
- The `grafana` MCP tool `search_tempo_traces` returns nothing. The scripts use the Tempo API, and
  dashboard drafting uses `grafana_api_request` for trace searches.
- Red→green record:
  - Seen red for the right reason: T-3 (did not compile against the missing API), T-5 ("no
    OrderCreateCommandProcessor span above the pipeline span") and T-9 (timed out waiting for the
    outbox publish span).
  - Green on first run, because T-3 to T-6 had already built what they check: T-4 (written and
    implemented together, never run red), T-7 (AC-2) and T-8 (AC-3, AC-4).
- T-10 found two test-wiring regressions, both fixed, before the full check went green (139
  suites, 0 failures):
  - the shared `CapturingSpanExporter` config was found by component scanning and put a span
    exporter into every test context. `TelemetryConfigurationTest.nothingExportedByDefault`
    failed. It is now a plain nested class `@Import`ed by `PipelineTracingIntegrationTest` only;
  - a row panel without a datasource on `oms-overview` failed `GrafanaDashboardsTest`. The
    Overview's new panels now sit without a row, like the rest of that dashboard.
- T-15 result (`evidence/overhead-after.json`, against `evidence/overhead-baseline.json`):
  - `oms_order_oms_processing_time` p99: 0.99 ms → 1.366 ms, limit 2.99 ms: PASS;
  - HTTP round trip p50/p95/p99: 54.2/62.2/69.6 ms → 57.5/65.0/73.9 ms, about +6%;
  - the HTTP figure covers the command work that the SLA metric misses (see the T-1 note). It is
    reported for judgement and is not part of AC-8.
- T-11 follow-up: the "Processor latency p95" query first grouped by `__name__`, which `rate()`
  drops, so the three processors showed as one series. It now groups by the processor's `class`
  tag.
- Reopened from verify after the spec-reviewer report (blocking: stale evidence; major: AC-2's
  "spans still close" assertion could not fail). Fixed:
  - AC-1: exact task-span sets per pipeline (6 for create, 9 for execution);
  - AC-2: the processor and HTTP spans of the failing trace must be exported, which proves they
    ended, and the pipeline must stop after `ValidateOrderTask`;
  - AC-4 bounds documented as real counts plus headroom (`oms.task` 25 for 19 names today);
  - `GrafanaDashboardsTest` now covers `oms-pipeline.json`: row panels are skipped, and it waits
    for the relay's first publish timer;
  - `dashboard-panel-check.ps1` strips `or on() vector(0)` before counting. This exposed a wrong
    metric name: dead letters are `kafka_dead_letters` (counter `kafka.dead.letters`), not
    `oms_dead_letters`, so the panel was fixed;
  - the live AC-5 check also requires `{ span.oms.correlation_id = … } > { kind = producer }`;
  - stray JVM crash logs (`hs_err_pid39260.log`, `replay_pid39260.log`) deleted.
- Re-running the live evidence hit `err-mimir-bucket-index-too-old`: the local Mimir's bucket
  index had stopped updating at 11:00Z, so every query over about an hour old failed (SPEC-0038's
  end-of-day panel). This is a stack fault, not this ticket. `docker compose restart mimir`
  recovered it, after which the smoke test and panel check passed (evidence refreshed).
