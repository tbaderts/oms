# Design — SPEC-0148: Carry the command trace context through the outbox

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Staging.** `OrderEventAppender` builds every `OutboxMessage` (three builders: PROJECTION,
  ORDER, EXECUTION) and saves it through `stage(...)`, inside the command's transaction. Each
  builder sets `.correlationId(...)` from the command.
- **Publishing.** `MessagePublisher.publishAsync(message, record)` starts the observation
  `oms.outbox.publish` (span `outbox publish <topic>`), opens its scope and calls
  `kafkaTemplate.send(...)`. The template has observation enabled, so its producer span is a
  child of the publish span and writes the `traceparent` header of the record.
- **The relay** calls the publisher on its own thread, where no command span is current. The
  publish span is therefore the root of a new trace, with its own sampling decision.
- **Tracing stack.** `spring-boot-starter-opentelemetry`: Micrometer Observation with Micrometer
  Tracing 1.7 bridged to the OpenTelemetry SDK. Main code uses no `Tracer` today.
  - The sampler is parent-based over a probability
    (`management.tracing.sampling.probability`, default 0.1): a span with a parent takes the
    parent's decision.
  - A tracing observation handler takes as parent the span that is current on the thread when the
    observation starts (`TracingObservationHandler#getParentSpan` reads `tracer.currentSpan()`).
  - `Tracer#traceContextBuilder()` builds a `TraceContext` from a trace id, a span id and a
    sampled flag; `tracer.currentTraceContext().newScope(context)` makes it current.
- **Entry points.** The REST server observation and the Kafka listener observation continue an
  incoming `traceparent`, so a command's spans are in the caller's trace when one was sent.
- **Redrive.** `OutboxRedriveService` un-parks the same outbox row; it does not write a new one.
- **Table `outbox`** has `correlation_id`; changelogs go up to 029.
- Existing tests: `ExchangeWorkflowIntegrationTest#publishedOrdersCarryTraceparent` reads the
  header of a published record; `OtlpExportIntegrationTest` sends a command with a `traceparent`.

Closest example: SPEC-0082, which added the publish observation and its attributes.

## Approach

### 1. A small component for the stored trace context

New class `org.example.oms.service.OutboxTraceContext` (a `@Component`; it takes
`ObjectProvider<Tracer>` and uses `Tracer.NOOP` when there is none, so publishers built by hand
in tests keep working):

| Method | What it does |
|---|---|
| `String current()` | The W3C `traceparent` of the span that is current on this thread: `00-<trace id>-<span id>-01` when it is sampled, `-00` when not. `null` without a current span |
| `CurrentTraceContext.Scope open(String traceParent)` | Parses the value and makes that context current. For `null` or an invalid value it returns a scope that does nothing |

- A value is valid when it matches `00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}` and neither id is
  all zeros. The sampled flag is the lowest bit of the last field.
- An invalid value is logged once per row at DEBUG (`Outbox row {}: stored trace context is not
  a traceparent, publishing in a new trace`) and never throws (AC-6).

### 2. Staging

`OutboxMessage` gets the field `traceParent` (column `trace_parent`). The three builders in
`OrderEventAppender` add `.traceParent(traces.current())`.

- The stored parent is the span that is current when the row is written, a task or pipeline span
  of the command. It is in the command's trace, which is what the criteria ask.
- An unsampled command still has a current span with valid ids, so its row stores a value that
  ends in `-00`.
- A command the schedulers start outside any trace stores `null`.
- The row is written in the command's transaction, so a refused command stores nothing (AC-9).

### 3. Publishing

In `MessagePublisher.publishAsync(message, record)` the observation starts inside the stored
context:

```java
try (CurrentTraceContext.Scope parent = traces.open(message.getTraceParent())) {
    observation.start();
}
try (Observation.Scope scope = observation.openScope()) {   // as today
    sent = kafkaTemplate.send(message.getTopic(), message.getAggregateId(), record);
}
```

- The publish span becomes a child of the stored span, in its trace (AC-1, AC-4).
- The parent-based sampler gives it the stored decision: a sampled command's publish spans are
  exported, an unsampled command's are not (AC-3).
- The template's producer span is a child of the publish span as today, so the record's
  `traceparent` names the command's trace, with the sampled flag of the command (AC-1 to AC-3).
- The stored context is only current while the observation starts. Nothing else on the relay
  thread runs in it.
- Every send of a row reads the same stored value: a retry (AC-7) and a redriven row (AC-8) add
  publish spans to the same trace.
- With `null` or an invalid value nothing is made current, and the span starts a new trace as
  today (AC-5, AC-6).
- The publisher's constructors gain the component; the one "without observations, for tests"
  passes one built on `Tracer.NOOP`.

Not changed: the dead-letter send of a parked row (`sendBytes`) and a redriven command (`send`)
keep their own behaviour; the attributes of the publish span; the ids on events and messages.

Mapping of the proposal's What Changes: the row stores the context → parts 1 and 2; the publish
span continues it, with its sampling decision, and the record carries it → part 3; a row without
a context → part 3; the knowledge-base page → Knowledge Base Updates.

## Contract Changes

None — no OpenAPI or Avro change. The `traceparent` header of published records already exists;
its value now names the command's trace.

## Data & Persistence

One new changelog `0NN-outbox-trace-parent.yaml`, with the next free number when the ticket is
implemented, included in `db.changelog-master.yaml`, without a context (the replica is migrated
with it too, as with every table change).

```yaml
- changeSet:
    id: 0NN-tag-before-outbox-trace-parent
    changes:
      - tagDatabase: { tag: before-0NN-outbox-trace-parent }
- changeSet:
    id: 0NN-outbox-trace-parent
    changes:
      - addColumn:
          tableName: outbox
          columns:
            - column: { name: trace_parent, type: VARCHAR(64) }
    rollback:
      - dropColumn: { tableName: outbox, columnName: trace_parent }
```

- Nullable, no default, no backfill: rows written before the change publish in a new trace.
- No index: the column is only read with its row.
- Entity: `@Column(name = "trace_parent", length = 64) private String traceParent;` in
  `OutboxMessage`.

## Events & Messaging

- Topics, payloads and keys are unchanged.
- **Header `traceparent`** of every record the relay publishes: trace id and sampled flag are the
  command's, when the row has a stored context.
- **Consumers** (oms-streaming-service, oms-exchange-simulator) continue the trace of the record
  they read, with no code change. A command the simulator sends back (an accept, a fill) is then
  in the trace of the order that caused it, and so are the messages that command produces.
- Idempotency and ordering are not touched: the trace context plays no part in either.

## Domain, State & Orchestration

None — no state, transition, validation or error response changes. A stored value that cannot be
parsed never fails a send.

## Alternatives & Decisions

- **D1 — Store the `traceparent` string, format and parse it in one small class.** Alternative:
  the `Propagator` bean with a map as carrier. Rejected: its `extract` returns a builder for a new
  span, which would put an extra span between the command and the publish; and the string is one
  fixed format of 55 characters.
- **D2 — Make the stored context current around `observation.start()`.** Alternative: build the
  publish span with the `Tracer` directly. Rejected: the observation also feeds the timer
  `oms.outbox.publish` and carries the attributes of SPEC-0082; keeping it means one code path.
- **D3 — The parent is the span current at staging, not the command's entry span.** Finding the
  entry span would need it passed down to the appender. Any span of the command satisfies the
  criteria, and the trace view shows which task wrote the row.
- **D4 — `tracestate` and baggage are not stored.** Nothing in the OMS sets either.
- **D5 — The whole flow follows the first sampling decision.** With the default of 0.1 that is
  one flow in ten complete, instead of one in a hundred with both halves. The volume of exported
  publish spans stays the same on average.
- **D6 — The dead-letter send is left alone.** It is not part of the proposal; a dead letter is
  found by its headers and the row's ids.
- No new dependency. The tests collect spans with a `SpanProcessor` bean built from SDK classes
  that are already on the classpath.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A long trace: a relay that is behind, or a redrive days later, adds spans to an old trace | Accepted in the proposal; the page on tracing says how it looks in Tempo |
| A caller that sends `traceparent` with the sampled flag on for every request raises the export volume | Already true for the command's own spans; the publish spans add one or two per command. Noted in observability.md |
| A future Micrometer version stops using the current span as parent | `MessagePublisherTraceTest` pins the behaviour; the build fails on an upgrade that changes it |
| The relay thread keeps a foreign context current | The scope is closed in a try-with-resources before the send; a test asserts no current span after `publishAsync` returns |
| Tests that build `OutboxMessage` or the publisher by hand | The field is nullable and the short constructor stays |
| The changelog number collides with another open ticket | The number is taken when the ticket is implemented |

## Test Strategy

- `OutboxTraceContextTest` and `MessagePublisherTraceTest` are unit tests with an OpenTelemetry
  SDK tracer built in the test (`SdkTracerProvider` with a collecting `SpanProcessor`, bridged by
  `OtelTracer`), a mocked `KafkaTemplate`, no Spring context.
- `OutboxTraceIntegrationTest` is a new class in `org.example.oms.integration` (Kafka and
  PostgreSQL by Testcontainers). A test configuration adds a collecting `SpanProcessor` bean.
  Sampling is forced per request with the `traceparent` the test sends (`-01` or `-00`), so no
  test depends on the probability.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `OutboxTraceIntegrationTest#aRestCommandsPublishSpanIsInItsTrace` | A REST create with a sampled `traceparent`: the span `outbox publish orders` has that trace id, its parent span id is one of the command's collected spans, and the record on `orders` has a `traceparent` with that trace id |
| AC-1 | unit | `MessagePublisherTraceTest#thePublishSpanIsAChildOfTheStoredSpan` | Trace id and parent span id of the exported publish span equal the stored value's |
| AC-2 | integration | `OutboxTraceIntegrationTest#aKafkaCommandsTraceReachesThePublishedRecord` | A command record with a `traceparent`: the published record's `traceparent` has the same trace id |
| AC-3 | integration | `OutboxTraceIntegrationTest#anUnsampledCommandExportsNoPublishSpan` | A REST create with `traceparent …-00`: no publish span is collected for the order, and the record's `traceparent` ends in `-00` with the request's trace id |
| AC-3 | unit | `MessagePublisherTraceTest#anUnsampledStoredContextIsNotExported` | Nothing exported; the span that was current for the send has the stored trace id and is not sampled |
| AC-4 | integration | `OutboxTraceIntegrationTest#everyRowOfAFillIsPublishedInTheFillsTrace` | A fill that stages several rows: every collected publish span of the fill has the fill command's trace id |
| AC-5 | unit | `MessagePublisherTraceTest#aRowWithoutAStoredContextStartsANewTrace` | With `traceParent` null: the publish span is exported as a root span, and the send completes |
| AC-5 | integration | `OutboxTraceIntegrationTest#aRowWrittenBeforeTheChangeIsPublished` | A row inserted by SQL with `trace_parent` NULL is published and removed from the outbox |
| AC-6 | unit | `MessagePublisherTraceTest#anInvalidStoredContextStartsANewTrace`, `OutboxTraceContextTest#rejectsWhatIsNotATraceparent` | For `garbage`, a wrong length, upper-case hex and all-zero ids: a new trace, no exception, the send completes |
| AC-7 | unit | `MessagePublisherTraceTest#aSecondSendIsInTheSameTrace` | The first send's future fails, the second succeeds: two publish spans with the stored trace id, the first with the error |
| AC-8 | integration | `OutboxTraceIntegrationTest#aRedrivenRowIsPublishedInItsCommandsTrace` | A row parked after a refused send and redriven through `OutboxRedriveService`: its publish span has the trace id stored on the row |
| AC-9 | integration | `OutboxTraceIntegrationTest#aRefusedCommandStoresNothing` | A command that is refused leaves no outbox row for its order |
| (format) | unit | `OutboxTraceContextTest#formatsTheCurrentSpan`, `#noCurrentSpanGivesNull`, `#openLeavesNothingCurrentAfterClose` | The value written for a sampled and an unsampled span; `null` without a span; no current span after the scope is closed |
| (existing) | integration | `ExchangeWorkflowIntegrationTest#publishedOrdersCarryTraceparent`, `OtlpExportIntegrationTest` | Stay green |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | comply | The header exists already; only its value changes, and consumers read it through the tracing library |
| P-05 | Every state change is recorded in the event log | n/a | No state change; the event log is not touched |
| P-06 | Kafka only through the transactional outbox | comply | The outbox stays the only way out; the row gains one column |
| P-07 | Schema changes through new Liquibase changesets | comply | A new changelog with a tag and a rollback |
| P-08 | Concurrency and idempotency are explicit | comply | The value is written once with the row and only read afterwards; retries read the same value |
| P-09 | Commands and queries stay separate | n/a | No API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition |
| P-11 | Layering and conventions | comply | A component in `service` next to the publisher; the entity field follows the existing columns |
| P-12 | Jackson 3 only | n/a | No JSON handling |
| P-13 | Errors and validation follow the framework specs | n/a | No error path; an unreadable value is ignored |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above |
| P-15 | Observability | comply | This is the change: one trace per flow, one sampling decision |
| P-16 | Security | comply | A trace context holds two random ids and a flag; nothing about the caller |
| P-17 | Simplicity and dependencies | comply | One small class, one column, no dependency (D1, D2) |
| P-18 | Modules build standalone | comply | oms-core only |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `oms-knowledge-base/architecture/patterns/logging-and-tracing.md` — the paragraph "The outbox
  breaks the trace on purpose" is replaced: the row carries the trace context, one flow is one
  trace, sampling is decided once, a row without a context starts a new trace. The span tree of
  SPEC-0082 gains the publish span and the consumers below it.
- `oms-knowledge-base/infrastructure/observability.md` — Traces: following a flow by trace id;
  the search by `oms.correlation_id` stays for rows without a context.
- `oms-knowledge-base/domain/model/outbox-message.md` — the `trace_parent` column.
- `oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md` and `log.md` —
  R-12 closed.
- `CLAUDE.md` — the trace note under Monitoring.
