# Verification — SPEC-0172: Keep reject reason in the streamed snapshot

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `SnapshotFieldsTest` of oms-streaming-service (evidence/oms-streaming-service-1.log; results from its JUnit report).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | The `SNAPSHOT` event carries the reject reason of the response | `SnapshotFieldsTest#aRejectedOrderHasItsReason` | PASS |
| AC-2 | Two notices, oldest first, equal to those of a live event | `SnapshotFieldsTest#theNoticesEqualThoseOfALiveEvent` | PASS |
| AC-3 | Without them: no reason and an empty list | `SnapshotFieldsTest#anOrderWithoutThemHasNone` | PASS |
| AC-4 | A notice with an unknown severity or without a time keeps its text, and the snapshot completes | `SnapshotFieldsTest#aNoticeThatCannotBeReadFullyKeepsItsText` | PASS |
| AC-5 | Every field on oms-ui's list has the response's value in the event | `SnapshotFieldsTest#everyListedOrderFieldHasTheResponsesValue`; `SnapshotFieldsTest#everyListedExecutionFieldHasTheResponsesValue` | PASS |

## Goal Assessment

An order in the snapshot now shows its reject reason and its notices, as the same order does live. The tests go from the text of the search response to the
streamed event as JSON, which is what the goal asks for. With the two lines removed from the client again, four of them fail, while the older tests
with a mocked client still pass.

**Where the code differs from the design:** the test does not read two hand-written JSON files into the generated models. Those models can be read with Jackson 2 only, which
P-12 forbids. The rows are made with the models and written as the response, so a field that the contract does not have does not compile.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract change |
| P-02 | Specification before code, generated models only | PASS | The generated `OrderNotice` is used |
| P-03 | Never edit generated code | N/A | No generated file in the diff |
| P-04 | Contracts evolve compatibly | N/A | No contract change; the event fills two fields it already had |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No update or idempotency rule changes |
| P-09 | Commands and queries stay separate | N/A | No command or query changes |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | The client reads, the provider maps, as before |
| P-12 | Jackson 3 only | PASS | `tools.jackson` in the client and in the test |
| P-13 | Errors and validation follow the framework specs | N/A | No error response changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a passing test. `anOrderWithoutThemHasNone` passed before the change and guards that case; the two tests of AC-5 were written after the fix and seen red by removing it again |
| P-15 | Observability | N/A | No new processing step |
| P-16 | Security | PASS | Both fields belong to orders the subscriber is entitled to; oms-core filters the search |
| P-17 | Simplicity and dependencies | PASS | No library and no build change |
| P-18 | Modules build standalone | PASS | oms-streaming-service passed its own check |
| P-19 | Documentation follows behaviour | PASS | `real-time-streaming.md`, FR-012 and `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 0 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 3 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | acceptance-review | The `updated` time of two pages was in the future: local time written as UTC | fixed | Set to the real time |
| F-2 | acceptance-review | `delivery/reviewer-eval.md` still said that the client does not read `rejectReason` | fixed | Put in the past tense, with this ticket |
| F-3 | acceptance-review | The design's JSON files were replaced by rows made with the generated models | fixed | Named in the Goal Assessment and in the notes of `tasks.md`; the reviewer confirmed the reason and rates the protection as equal |

## Automated Evidence

`evidence/last-run.json`: 2026-12-27 15:07 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-streaming-service | `./gradlew check` | 0 | 140 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 7 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 2 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 8 s |

The working tree also held changes that do not belong to this ticket: `docker-compose.yml`, `cockpit.yaml`, `CLAUDE.md`, and instructions for AI agents, among
them pages in `oms-knowledge-base/delivery/`.

## Follow-ups

- `ui/admin-ui.md` names the execution's `status` as an example of a History-only column, although `streamedFields.json` lists it as streamed. SPEC-0173 changes that
  page and can correct it.

## Verdict

Verdict: GOAL MET
