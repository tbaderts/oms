# Verification — SPEC-0082: Deepen oms-core OpenTelemetry instrumentation and dashboards

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Test evidence comes from the final `spec verify` run (`evidence/last-run.json`,
`evidence/oms-core-1.log`): the full oms-core `./gradlew check`, with results in
`oms-core/build/test-results/test/TEST-*.xml`. Live evidence comes from the compose stack, with
oms-core rebuilt from this tree.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | HTTP create and Kafka execution each give entry → processor → pipeline → exactly one span per task, with `oms.order_id`, `oms.correlation_id` and `oms.command_type` on the pipeline span, in one trace | `PipelineTracingIntegrationTest#httpOrderCreateTracesProcessorPipelineAndTasks` (HTTP span ancestor of `OrderCreateCommandProcessor` span, exact 6-task set) and `#kafkaExecutionTracesUnderConsumerSpan` (consumer span on the command topic, ancestor of `ExecutionCommandProcessor`, exact 9-task set); `TaskOrchestratorObservationTest#pipelineAndTaskObservationsAreNested`; `OrderTaskContextObservationKeysTest` (4). Live: `evidence/lgtm-smoke-test.txt` S82-AC-6 `>>` queries | PASS |
| AC-2 | A failing task gives ERROR task and pipeline spans, `exception.type` recorded, and the enclosing spans still close | `PipelineTracingIntegrationTest#failedTaskMarksSpansAsError`: ERROR on `task ValidateOrderTask` and the pipeline span; `exception.type` ends in `TaskFailureException`; the processor and HTTP spans of the failing trace were exported, which proves they ended; the pipeline stopped before `PersistOrderTask`. `TaskOrchestratorObservationTest#taskExceptionIsRecordedOnObservation`, `#failedResultWithoutExceptionIsRecordedAsTaskFailure` | PASS |
| AC-3 | Per-pipeline and per-task timers tagged by name and `outcome`, counts 1/1; processor `@Observed` timers registered | `TaskOrchestratorObservationTest#timersTaggedByPipelineTaskAndOutcome` (exact counts 1/1, including `error=TaskFailureException`); `PipelineTracingIntegrationTest#processorAndPipelineTimersRegistered` (context registry). Live: Mimir `oms_pipeline_count` 4 series, `oms_task_count` 23 series | PASS |
| AC-4 | No id-like tag key or value on `oms.*` or `task.*` meters; distinct values per key bounded | `PipelineTracingIntegrationTest#noIdLikeMetricTags`: id keys and id-shaped values rejected; bounds exact for closed sets (3 pipelines, 4 outcomes), elsewhere real count plus documented headroom | PASS |
| AC-5 | A correlation id finds both the command trace and the relay's publish trace, which holds a Kafka producer span for the order topic | `PipelineTracingIntegrationTest#outboxPublishSpanCarriesCorrelationId` (publish span with ids; PRODUCER child on the order topic; different trace from the pipeline span with the same id). Live: S82-AC-5 `traces=2`, and `{ span.oms.correlation_id = … } > { kind = producer }` `traces=1` | PASS |
| AC-6 | Smoke test: pipeline span below the HTTP and Kafka entry spans in Tempo, pipeline and task series in Mimir, `oms-pipeline` in folder OMS, exit 0 | `evidence/lgtm-smoke-test.txt`: all nine S82 checks PASS, "ALL CHECKS PASS" | PASS |
| AC-7 | Every panel query of the three dashboards runs, and none is unexpectedly empty | `evidence/dashboard-panel-check.txt`: panels=50 failed=0 unexpected-empty=0, exit 0. The `or on() vector(0)` fallbacks are stripped, so PASS means the metric has series. Also `GrafanaDashboardsTest`, which now covers `oms-pipeline.json` | PASS |
| AC-8 | p99 `oms_order_oms_processing_time` ≤ max(baseline × 1.10, baseline + 2 ms) | `evidence/overhead-baseline.json` 0.99 ms → `evidence/overhead-after.json` 1.366 ms, limit 2.99 ms. Secondary, not part of the AC: HTTP round trip p50/p99 54.2/69.6 → 57.5/73.9 ms (+6%) | PASS |

## Goal Assessment

The goal asks for four things:
- detailed OpenTelemetry instrumentation of oms-core's internal processing (pipelines,
  performance, errors and bottlenecks) for Grafana LGTM;
- an analysis of what is there already;
- better end-to-end visibility, including better or new dashboards;
- the state of the Grafana MCP server.

**Met for oms-core:**
- **Analysis.** It is in proposal.md → Why, measured on the live stack on 2026-11-29. It also
  corrected a first wrong conclusion (the proposal was reopened).
- **Pipelines.** Every command is now traced from its entry span through processor, pipeline and
  per-task spans, and timed per pipeline and per task.
- **Errors.** They show as error spans and as `error` and `outcome` tags.
- **Bottlenecks.** They show on the OMS Pipeline dashboard: mean time per task, the ten slowest
  tasks, connection-pool acquire time, repository p95 and publish p95. Slow and failed traces are
  one click away.
- **End to end across the outbox.** Searching by `span.oms.correlation_id` joins the flow.
- **Overview and Services** gained the health and DB signals that were previously collected but
  never shown.
- **The Grafana MCP server** is configured and works, except `search_tempo_traces`, which returns
  nothing. The workaround is documented in CLAUDE.md and the KB.

**Deliberately not done, and allowed by the goal** ("oms-core first, … all oms services
eventually"):
- oms-streaming-service, oms-exchange-simulator and oms-price-service are not yet instrumented
  below their entry spans;
- exemplars (metric → trace links in panels) and alert rules are not part of this ticket.

See Follow-ups.

**Deviations from the proposal text, recorded:**
- Dead letters were promised on the existing dashboards but are only on OMS Pipeline. On the
  Overview, a series that may never exist would break SPEC-0038's smoke check (design.md,
  "Changed during implementation").
- The proposal's Why named `oms_dead_letters` as a metric already received. The real name is
  `kafka_dead_letters`, and that counter appears only after a first dead letter, so nothing was
  in Mimir. The panel uses the correct name.

**Caveat on AC-8:** `oms_order_oms_processing_time` measures well under 1 ms of a command whose
HTTP round trip is about 55 ms, so it covers little of the instrumented path. The HTTP round
trip, which does cover it, rose about 6% (p99 69.6 → 73.9 ms) at sampling 1.0. That is within
the 10% the AC had in mind, but it is a single run per side on a developer machine.

No material gap for the oms-core scope.

## Policy Review

Checked against the working-tree diff of this ticket's files.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No OpenAPI or Avro file touched. |
| P-02 | Specification before code, generated models only | N/A | No API or message change. |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` changed. |
| P-04 | Contracts evolve compatibly | N/A | No contract change. |
| P-05 | Every state change is recorded in the event log | N/A | No state change added. `OrderEventAppender` appends exactly as before, and only also sets `correlationId` on the outbox row it stages. |
| P-06 | Kafka only through the transactional outbox | PASS | The only send is still `MessagePublisher.publishAsync` from `OutboxRelay`. The observation wraps the existing `kafkaTemplate.send` and returns the same future; `MessagePublisherTest` (7) is green. |
| P-07 | Schema changes through new Liquibase changesets | PASS | New `021-outbox-correlation-id.yaml` (tag plus nullable addColumn with rollback), included last. 001–020 untouched. `LiquibaseMigrationIntegrationTest` and every context (`ddl-auto: validate`) pass. |
| P-08 | Concurrency and idempotency are explicit | N/A | No change to `txNr`, unique keys or duplicate handling. |
| P-09 | Commands and queries stay separate | N/A | Query path untouched. |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Pipelines and tasks are unchanged. The orchestrator returns the same `PipelineResult`/`TaskResult`, and `TaskOrchestratorTest` (12) is green. |
| P-11 | Layering and conventions | PASS | The orchestrator stays generic: OMS keys come from `OrderTaskContext` overrides. Constructor injection, with no-arg constructors for hand-built tests. |
| P-12 | Jackson 3 only | PASS | New tests use `tools.jackson.databind.json.JsonMapper`; no `com.fasterxml` imports added. |
| P-13 | Errors and validation follow the framework specs | PASS | No error response changes (the invalid order still gets 400). Failures are recorded on observations as well as returned, never swallowed. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC maps to tests or to live-stack scripts with saved output. The reviewer's AC-1/AC-2 weaknesses are fixed. Red→green is recorded honestly in tasks.md → Notes: T-3, T-5 and T-9 were seen red; T-4, T-7 and T-8 were green on first run. |
| P-15 | Observability | PASS | This is the ticket's subject. Trace propagation across Kafka is unchanged (`OtlpExportIntegrationTest#kafkaCommandContinuesTheProducersTrace` green). |
| P-16 | Security | PASS | No secrets: the scripts read `GF_SECURITY_ADMIN_PASSWORD`, defaulting to the compose default `secret` as the existing smoke test does. Span attributes hold ids only, never payloads. |
| P-17 | Simplicity and dependencies | PASS | `build.gradle` unchanged; no new dependency. Decisions, including those changed during implementation, are in design.md. |
| P-18 | Modules build standalone | PASS | `./gradlew check` in oms-core passes. No contract change, so no consumer builds are needed. |
| P-19 | Documentation follows behaviour | PASS | Updated: `task-orchestrator.md`, `logging-and-tracing.md`, `observability.md`, `NFR-007-observability.md`, `outbox-message.md` and CLAUDE.md Monitoring. `okf-check`: 0 errors, and none of the warnings are on these pages. No OpenWiki page edited. |

## Independent Review

The spec-reviewer agent found no production-code defects. Its verdict was NOT MET because of the
test evidence. Each finding and its resolution:

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | blocking | AC-1 test changed after the last `spec verify`; evidence stale | Fixed: the implement stage was reopened, and `spec verify` was re-run on the final tree (Automated Evidence). |
| 2 | major | AC-2 "remaining spans still close" asserted `hasEnded()` on exported spans, which cannot fail | Fixed: the test now requires the processor and HTTP spans of the failing trace to be exported (ended), and the pipeline to stop before `PersistOrderTask`. |
| 3 | minor | `GrafanaDashboardsTest` did not cover `oms-pipeline.json` | Fixed: added to `EXPECTED`. Row panels are skipped (no query), and the test waits for the relay's first publish timer. |
| 4 | minor | AC-4 bounds are fixed numbers | Fixed: documented as exact for closed sets, real count plus headroom elsewhere; `oms.task` tightened from 40 to 25 (19 today). |
| 5 | minor | AC-8 metric covers little of the path | Accepted and reported: the HTTP round-trip comparison (+6%) is in AC-8's row and in the Goal Assessment. |
| 6 | minor | Panel check counted `or on() vector(0)` as data | Fixed: fallbacks are stripped. This exposed a real bug: the dead-letter panel queried a non-existent `oms_dead_letters`, now `kafka_dead_letters`. |
| 7 | minor | Live AC-5 check did not require a producer span | Fixed: added `{ span.oms.correlation_id = … } > { kind = producer }` (PASS, traces=1). |
| 8 | minor | Dead letters promised on existing dashboards | Accepted, stated in the Goal Assessment with the reason. |
| 9 | minor | Untracked JVM crash logs in oms-core | Fixed: deleted (they came from this session's Gradle run at 09:43). |

Goal gap noted by the reviewer: no follow-up tickets yet for the other services and exemplars.
They are listed below.

## Automated Evidence

- **`evidence/last-run.json`** (final `spec verify`): modules oms-core and oms-knowledge-base.
  Policy check: 0 errors; warnings are only R11 on the pre-existing, untracked `openwiki/` files.
  oms-core `gradlew.bat check` exits 0 (`evidence/oms-core-1.log`).
- **Live stack** (compose, oms-core rebuilt from this tree):
  - `lgtm-smoke-test.ps1`: exit 0, "ALL CHECKS PASS" (`evidence/lgtm-smoke-test.txt`);
  - `dashboard-panel-check.ps1`: exit 0, 50 panels (`evidence/dashboard-panel-check.txt`);
  - `instrumentation-overhead.ps1`: baseline before any code change, and after
    (`evidence/overhead-*.json`).
- **Stack fault during the re-run:** the local Mimir's bucket index had stopped updating
  (`err-mimir-bucket-index-too-old`), so long-range queries failed. `docker compose restart mimir`
  recovered it before the final live runs. See Follow-ups.

## Follow-ups

- **Instrument the other services the same way** (the goal's "eventually all oms services"):
  - oms-streaming-service, oms-exchange-simulator and oms-price-service already have entry
    spans; add spans and timers below them, reusing the `oms.*` attribute and metric
    conventions;
  - extend `dashboard-panel-check.ps1` and the OMS Pipeline dashboard (or a sibling) to them.
- **Exemplars:** enable exemplar storage in Mimir and exemplars in the OTLP export, so latency
  panels link straight to traces.
- **Alert rules** on pipeline failure ratio, task p95, publish errors, connection-pool pending and
  dead letters.
- **The local Mimir's bucket index went stale** (compactor stopped updating it at 11:00Z). Find
  out why, possibly memory pressure (a JVM in this session failed with "malloc failed" at 09:43),
  and consider `blocks_storage.bucket_store.bucket_index.max_stale_period` or compactor settings
  for the single-node stack.
- **`oms_order_oms_processing_time` measures well under 1 ms of a command taking about 55 ms**
  end to end. Check what its checkpoints really bracket (see `OrderSlaRecorder`), since it is the
  headline SLA metric.
- **The `grafana` MCP server's `search_tempo_traces` returns nothing**, while Tempo and Grafana
  search work. Report it upstream, or pin an `mcp-grafana` version where it works.

## Verdict

Verdict: GOAL MET
