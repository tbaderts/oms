# Tasks — SPEC-0148: Carry the command trace context through the outbox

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
> - [x] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Write `OutboxTraceContextTest` failing, with an OpenTelemetry SDK tracer built in the test (`SdkTracerProvider` with a collecting `SpanProcessor`, bridged by `OtelTracer`): `formatsTheCurrentSpan` (sampled ends in `-01`, unsampled in `-00`), `noCurrentSpanGivesNull`, `rejectsWhatIsNotATraceparent` (`garbage`, a wrong length, upper-case hex, all-zero ids: a scope that does nothing, no exception) and `openLeavesNothingCurrentAfterClose`. Then add the component `OutboxTraceContext` with `current()` and `open(String)`, on `ObjectProvider<Tracer>` with `Tracer.NOOP` as fallback, logging an invalid value at DEBUG (AC-6)
  - files: oms-core/src/main/java/org/example/oms/service/OutboxTraceContext.java, oms-core/src/test/java/org/example/oms/service/OutboxTraceContextTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.OutboxTraceContextTest'` passes
- [x] **T-2** Add the changelog with the next free number (the tag changeset, then `trace_parent VARCHAR(64)` on `outbox` with its rollback, no context), include it in `db.changelog-master.yaml`, and add `traceParent` to `OutboxMessage` (AC-5)
  - files: oms-core/src/main/resources/db/changelog/034-outbox-trace-parent.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/main/java/org/example/oms/model/OutboxMessage.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-3** Write `MessagePublisherTraceTest` failing (the SDK tracer of T-1, a mocked `KafkaTemplate`, no Spring context): `thePublishSpanIsAChildOfTheStoredSpan`, `anUnsampledStoredContextIsNotExported`, `aRowWithoutAStoredContextStartsANewTrace`, `anInvalidStoredContextStartsANewTrace`, `aSecondSendIsInTheSameTrace`, and that no span is current after `publishAsync` returns. Then make `MessagePublisher.publishAsync` start its observation inside `traces.open(message.getTraceParent())` and close that scope before the send; the constructors gain the component, and the one without observations passes one built on `Tracer.NOOP` (AC-1, AC-3, AC-5, AC-6, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/MessagePublisher.java, oms-core/src/test/java/org/example/oms/service/MessagePublisherTraceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.MessagePublisherTraceTest' --tests 'org.example.oms.service.OutboxRelayTest'` passes
- [x] **T-4** Write `OutboxTraceIntegrationTest` failing (new class in `org.example.oms.integration`, a test configuration with a collecting `SpanProcessor` bean, sampling forced by the `traceparent` the test sends): `aRestCommandsPublishSpanIsInItsTrace`, `aKafkaCommandsTraceReachesThePublishedRecord`, `anUnsampledCommandExportsNoPublishSpan`, `everyRowOfAFillIsPublishedInTheFillsTrace`, `aRowWrittenBeforeTheChangeIsPublished`, `aRedrivenRowIsPublishedInItsCommandsTrace` and `aRefusedCommandStoresNothing`. Then add `.traceParent(traces.current())` to the three outbox builders in `OrderEventAppender` (AC-1, AC-2, AC-3, AC-4, AC-5, AC-8, AC-9)
  - files: oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java, oms-core/src/test/java/org/example/oms/integration/OutboxTraceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OutboxTraceIntegrationTest' --tests 'org.example.oms.integration.ExchangeWorkflowIntegrationTest' --tests 'org.example.oms.integration.OtlpExportIntegrationTest'` passes
- [x] **T-5** Update the knowledge base and CLAUDE.md: `architecture/patterns/logging-and-tracing.md` (replace the paragraph "The outbox breaks the trace on purpose": the row carries the trace context, one flow is one trace, sampling is decided once, a row without a context starts a new trace, how a late publish or a redrive looks in Tempo; the span tree gains the publish span and the consumers below it), `infrastructure/observability.md` Traces (following a flow by trace id; the search by `oms.correlation_id` stays for rows without a context; a caller that always sends a sampled `traceparent` raises the export volume), `domain/model/outbox-message.md` (the `trace_parent` column), `architecture-review-2026-12-16.md` and `log.md` (R-12 closed), the trace note in CLAUDE.md's Monitoring section (AC-1)
  - files: oms-knowledge-base/architecture/patterns/logging-and-tracing.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/domain/model/outbox-message.md, oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md, oms-knowledge-base/log.md, CLAUDE.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-6** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0148` exits 0

## Notes

- The changelog takes the next free number when T-2 is done; it is `034`. The
  file name, the changeset ids and the tag carry the same number.
- If the Micrometer tracing handler does not take the context made current by `open(...)` as the
  parent (T-3's first test stays red with the code of the design), stop and reopen the design:
  decision D2 rests on that behaviour.
- SPEC-0141 moves `MessagePublisher`'s `Published …` line to DEBUG and SPEC-0142 changes the
  relay. The ticket is implemented in the oms-core lane, one ticket at a time.
- `OutboxTraceContext.open` takes the row, not the string, so that its DEBUG line can name the row.
- The test tracer needs `micrometer-tracing-bridge-otel` on the test compile classpath. It was already on the
  runtime classpath through the OpenTelemetry starter, at the same managed version (`build.gradle`).
- The tests collect spans with the existing `CapturingSpanExporter` instead of a new `SpanProcessor`.
- `PipelineTracingIntegrationTest#outboxPublishSpanCarriesCorrelationId` asserted that the publish starts a new
  trace. It now asserts the opposite, which is this ticket's goal.
- Not in the plan: `lgtm-smoke-test.ps1` waited for two traces per correlation id and would have failed; it now looks
  for the publish span below the command's pipeline span. `NFR-007-observability.md` described the split too. The
  script was not run: there is no PowerShell on this machine.
- `architecture-review-2026-12-16.md` is a point-in-time page and is not rewritten; `log.md` records that R-12 is closed.
- After the independent review: the create-path profiler (`CreatePathProfile`, SPEC-0116) leaves out `outbox publish …`
  and what is below it, which now sits in the create's trace but is not part of the request.
