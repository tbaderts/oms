# Proposal — SPEC-0148: Carry the command trace context through the outbox

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The outbox splits every flow into two traces. This is finding R-12 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).

- A command's trace ends when its transaction commits. The relay publishes the outbox row in a new
  trace (`MessagePublisher`, the `oms.outbox.publish` observation).
  [Logging and Tracing](../../../oms-knowledge-base/architecture/patterns/logging-and-tracing.md)
  records this as a choice: "The outbox breaks the trace on purpose."
- The two halves are joined by searching Tempo for `oms.correlation_id`. That join has two limits:
  - a REST command need not carry a correlation id (SPEC-0145 changes that);
  - each half takes its own sampling decision. At the default probability of 0.1, one flow in a
    hundred has both halves.
- The streaming service and the simulator continue the relay's trace. So a consumer's trace never
  leads back to the command that caused the message.

If nothing is done, following an order from the client's request to the blotter means two searches
and luck with the sampling.

## What Changes

- **The outbox row stores the command's trace context** (the W3C `traceparent`), next to
  `correlation_id`.
- **The relay's publish span continues that trace.** The span `outbox publish <topic>` is a child
  of the command's span, in the command's trace.
- **The publish takes the command's sampling decision.** A sampled command has its publish spans
  exported; an unsampled command has none.
- **The published record carries that trace** in its `traceparent` header, so the streaming
  service and the simulator continue the command's trace.
- **A row without a stored trace context is published in a new trace**, as today.
- **Logging and Tracing is rewritten** where it records the split as a choice.
- Unchanged: the ids on events and messages (`commandId`, `correlationId`, `causationId`), and the
  search by `oms.correlation_id`.

## Scope

### In scope

- The trace context on the outbox row and its use by the relay, in oms-core.
- The knowledge-base page on logging and tracing, and the Traces section of observability.md.

### Out of scope

- **The trace context on `order_events`.** The event keeps its ids, not a trace id.
- **Changing the sampling probability.**
- **Span links.** See Open Questions.
- **The consumers' code.** They already continue the trace of the record they read.
- **Commands the schedulers start.** They get a trace context on the row only if they run in a
  trace today; otherwise their rows publish in a new trace.

## Acceptance Criteria

- **AC-1** — Given a sampled command over REST that is applied, when the relay publishes its
  message, then the publish span has the command's trace id and its parent is a span of the
  command, and the record's `traceparent` header carries that trace id.
- **AC-2** — Given a command over Kafka whose record carried a `traceparent`, when the relay
  publishes its message, then the published record's `traceparent` has the same trace id as the
  record that was consumed.
- **AC-3** — Given a command that is not sampled, when the relay publishes its message, then no
  publish span is exported, and the record's `traceparent` header has the sampled flag off.
- **AC-4** — Given a fill that produces several outbox rows, when they are published, then all
  their publish spans are in the command's trace.
- **AC-5** — Given an outbox row written before this change, with no trace context, when it is
  published, then it is published in a new trace without an error.
- **AC-6** — Given an outbox row whose stored trace context is not a valid `traceparent`, when it
  is published, then it is published in a new trace, and the send is not failed for it.
- **AC-7** — Given a row whose first send fails, when it is sent again, then the second publish
  span is in the same trace as the first.
- **AC-8** — Given a parked row that an operator redrives, when it is published, then its publish
  span is in the trace of the command that wrote it.
- **AC-9** — Given a command that is refused, when its transaction rolls back, then no outbox row
  and no trace context is stored.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None. The trace context travels in the record header, as today |
| Data (tables, migrations) | One new Liquibase changelog (next free number): a nullable trace-context column on the outbox table |
| Events / Kafka topics | The `traceparent` header of published records now names the command's trace. Payloads unchanged |
| Consumers (oms-ui, downstream) | The streaming service's and the simulator's spans join the command's trace. No code change there. Saved Tempo searches by `oms.correlation_id` keep working |
| Knowledge base | `architecture/patterns/logging-and-tracing.md`, `infrastructure/observability.md` (Traces), CLAUDE.md (the trace note under Monitoring), `log.md` (R-12 closed) |

## Open Questions

- [resolved] Continue the command's trace, or start a new one with a span link? → continue it.
  One flow is then one trace, a consumer's trace leads back to the command directly, and one
  sampling decision covers the whole flow. A span link would keep two traces and need the reader
  to follow the link.
- [resolved] A relay that is behind publishes long after the command's span ended. Is that a
  problem? → no. A child span may start after its parent ended. The gap is the outbox dwell, which
  the trace then shows.
- [resolved] A row redriven days later adds a span to an old trace. → accepted. Tempo keeps
  traces for its retention; after that the span stands alone, as a new trace would.
- [resolved] Does this ticket depend on SPEC-0145? → no. With the trace context on the row, the
  join no longer needs the correlation id.
