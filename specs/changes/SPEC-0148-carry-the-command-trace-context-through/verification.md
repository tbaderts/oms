# Verification — SPEC-0148: Carry the command trace context through the outbox

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All ran and passed in the latest `spec verify`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A REST command's publish span and record are in its trace | `OutboxTraceIntegrationTest#aRestCommandsPublishSpanIsInItsTrace`, `MessagePublisherTraceTest#thePublishSpanIsAChildOfTheStoredSpan` | PASS |
| AC-2 | The same for a command over Kafka | `OutboxTraceIntegrationTest#aKafkaCommandsTraceReachesThePublishedRecord` | PASS |
| AC-3 | An unsampled command exports no publish span | `OutboxTraceIntegrationTest#anUnsampledCommandExportsNoPublishSpan`, `MessagePublisherTraceTest#anUnsampledStoredContextIsNotExported` | PASS |
| AC-4 | Every row of a fill is in the fill's trace | `OutboxTraceIntegrationTest#everyRowOfAFillIsPublishedInTheFillsTrace`: three topics, and no publish of the order in another trace | PASS |
| AC-5 | A row without a context is published in a new trace | `OutboxTraceIntegrationTest#aRowWrittenBeforeTheChangeIsPublished`, `MessagePublisherTraceTest#aRowWithoutAStoredContextStartsANewTrace` | PASS |
| AC-6 | An unreadable context never fails a send | `MessagePublisherTraceTest#anInvalidStoredContextStartsANewTrace`, `OutboxTraceContextTest#rejectsWhatIsNotATraceparent` | PASS |
| AC-7 | A retry is in the same trace | `MessagePublisherTraceTest#aSecondSendIsInTheSameTrace`: two sends by the publisher, not a retry by the relay | PASS |
| AC-8 | So is a redriven row | `OutboxTraceIntegrationTest#aRedrivenRowIsPublishedInItsCommandsTrace` | PASS |
| AC-9 | A refused command stores nothing | `OutboxTraceIntegrationTest#aRefusedCommandStoresNothing`: refused before a row was staged, not after | PASS |

## Goal Assessment

The goal is met: the outbox row stores the command's `traceparent`, and the publish span continues that trace with its
sampling decision. `logging-and-tracing.md` no longer records the split as a choice.

Limits:
- No single test follows a command into a real consumer's span. That last hop rests on the published header and on the
  consumers' own tests, which continue an incoming `traceparent`.
- `lgtm-smoke-test.ps1` was changed to the new behaviour but not run: this machine has no PowerShell.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract involved |
| P-02 | Specification before code, generated models only | N/A | No API or model change |
| P-03 | Never edit generated code | N/A | No generated file touched |
| P-04 | Contracts evolve compatibly | PASS | The header existed; only its value changes |
| P-05 | Every state change is recorded in the event log | N/A | No state change |
| P-06 | Kafka only through the transactional outbox | PASS | The outbox stays the only way out; the row gains one column |
| P-07 | Schema changes through new Liquibase changesets | PASS | New changelog 034 with tag and rollback |
| P-08 | Concurrency and idempotency are explicit | PASS | Written once with the row, read only afterwards |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | A component in `service` next to the publisher; ArchUnit rules pass |
| P-12 | Jackson 3 only | N/A | No JSON handling |
| P-13 | Errors and validation follow the framework specs | N/A | No error path; an unreadable value is ignored |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a test, and the behaviour tests were seen failing against stubs. Tests of the unchanged case (no or an invalid context) passed from the start; the profiler test was written with its fix |
| P-15 | Observability | PASS | This is the change: one trace per flow, one sampling decision |
| P-16 | Security | PASS | Two random ids and a flag; nothing about the caller |
| P-17 | Simplicity and dependencies | PASS | One class, one column. `micrometer-tracing-bridge-otel` was added to the test compile classpath; the design said no build change. The application already runs with it, and its version is managed |
| P-18 | Modules build standalone | PASS | oms-core only |
| P-19 | Documentation follows behaviour | PASS | Knowledge base and CLAUDE.md updated; the point-in-time review page is not rewritten, `log.md` closes R-12 |

## Independent Review

The `spec-reviewer` agent read the code, the tests and their first results (it ran nothing): goal met, no blocking or
major finding. The fixes were made after the review and were not reviewed again.

1. A page said a row without a context is published in the relay's trace: **fixed**, it is a trace of its own.
2. NFR-007 still spoke of two halves of a flow: **fixed**.
3. The create-path profiler would have counted what happens after the response: **fixed**, tested.
4. AC-4 did not exclude publishes in other traces: **fixed**.
5. AC-9 refuses the command before a row is staged: **not changed**; the value is a column of a row that rolls back with it.
6. The test dependency differs from the design: **declared**, see P-17.
7. Time stamps in the future on knowledge base pages: **fixed**.
8. The generated wiki describes the old split: see Follow-ups.

## Automated Evidence

`evidence/last-run.json`, PASS on 2026-12-25; every command exited 0.

| Module | Tests |
|---|---|
| oms-core | 1,392 unit (4 skipped), 636 integration (1 skipped) |
| oms-knowledge-base | its five checks |

## Follow-ups

- Run `lgtm-smoke-test.ps1` on a machine with PowerShell and the stack.
- Regenerate `openwiki/` (`operations/observability.md`, `oms-core/outbox-and-kafka-publishing.md`).

## Verdict

Verdict: GOAL MET
