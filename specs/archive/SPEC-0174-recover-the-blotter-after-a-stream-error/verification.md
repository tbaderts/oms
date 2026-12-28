# Verification — SPEC-0174: Recover the blotter after a stream error

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Java results are from the JUnit reports of the modules' own checks, the UI's from its test run.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Subscribes again after 3, 6, 12, 24, 48, 48 s | `StreamingBlotter.test.tsx` "subscribes again after 3, 6, 12, 24, 48 and 48 s"; `backoff.test.ts` "doubles up to sixteen times" | PASS |
| AC-2 | Until a new snapshot is in: not "connected", a note, the old rows | `StreamingBlotter.test.tsx` "says that its rows are not live and keeps them, also after failed tries"; `rowStore.test.ts` "an abandoned replacement changes nothing" | PASS |
| AC-3 | After it: exactly the new rows, no note, "connected", 3 s again | `StreamingBlotter.test.tsx` "a recovery replaces the rows in one step", "without a snapshot a recovery starts empty"; `rowStore.test.ts` "a replacement keeps the rows until it ends" | PASS |
| AC-4 | Another filter that works clears the error | `StreamingBlotter.test.tsx` "another filter that works clears the error" | PASS |
| AC-5 | Retry touches only this blotter | `StreamingBlotter.test.tsx` "Retry subscribes only this blotter" | PASS |
| AC-6 | A refused filter waits for a change | `StreamingBlotter.test.tsx` "a refused filter is not tried again until it changes"; `RSocketStreamingService.test.ts` "passes on the code of a refusal"; `EntitledStreamIntegrationTest#aRefusedFilterEndsTheStreamWithItsReason` | PASS |
| AC-7 | A pending try is cancelled, never two streams | `StreamingBlotter.test.tsx` "a pending try is cancelled by Disconnect, a filter change and unmounting" | PASS |
| AC-8 | Each try carries a token fetched for it | `RSocketStreamingService.test.ts` "every subscription carries a token fetched for it" | PASS |
| AC-9 | A stream that completes behaves the same | `StreamingBlotter.test.tsx` "a stream that completes is treated like one that fails" | PASS |

## Goal Assessment

A live blotter whose stream ends now recovers without the user. Until it has, it says that its rows are not live and keeps them on screen. Retry no longer cuts the other blotters.

**Left out on purpose:** the order detail dialog keeps the data it has and does not subscribe again (proposal, scope).

**Where the code differs from the design:** after a filter change on a live blotter the status stays "connected" with "Loading snapshot...", as before the ticket, where the
design's table says "not live". No old rows are on screen then. The 3 s after which a stream without a snapshot counts as working start when its request is sent.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract change |
| P-02 | Specification before code, generated models only | N/A | No contract or model change |
| P-03 | Never edit generated code | N/A | No generated file in the diff |
| P-04 | Contracts evolve compatibly | N/A | No contract change; the text of a refusal is unchanged, only its code is new |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No update or idempotency rule |
| P-09 | Commands and queries stay separate | N/A | No command or query |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | The service carries the error, the store swaps the rows, the component decides |
| P-12 | Jackson 3 only | PASS | No JSON code in the diff |
| P-13 | Errors and validation follow the framework specs | PASS | The refusal keeps its text and gets a code of its own |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each test was seen failing before its code, also those of the review fixes |
| P-15 | Observability | PASS | A refusal is still one warning; the overflow counter is unchanged |
| P-16 | Security | PASS | Each try carries a fresh token; authentication and entitlement are unchanged |
| P-17 | Simplicity and dependencies | PASS | No library; one backoff function for the connection and the blotter |
| P-18 | Modules build standalone | PASS | Every module passed its own check |
| P-19 | Documentation follows behaviour | PASS | Four pages, both READMEs and `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 4 |
| security-review | yes | 0 |
| acceptance-review | yes | 5 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | "Loading snapshot..." stayed after Disconnect while a recovery snapshot was loading | fixed | Disconnect ends the snapshot; test "Disconnect while a snapshot loads ends the loading, and the rows stay" failed before |
| F-2 | code-review | Without a snapshot, a blotter counted as live 3 s after subscribing, even while its token was still being fetched | fixed | The 3 s start when the request is sent (`onOpen`); tests "without a snapshot, waiting for a token does not count as a stream that works" (failed before) and "reports a stream as open only when its request is sent…" |
| F-3 | code-review | With a server that sends no end marker, a recovery in a quiet market stays not live until the next event | rejected | Every snapshot of the streaming service ends with `SNAPSHOT_END` (`KafkaEventStreamProvider`), and the status is honest meanwhile |
| F-4 | code-review | Second round: without a snapshot, a refusal that takes longer than 3 s counts as success first | rejected | Approved decision D5. The server asks nothing outside for such a stream, so a refusal comes at once |
| F-5 | acceptance-review | `real-time-streaming.md` still called a refusal `APPLICATION_ERROR` | fixed | Text corrected |
| F-6 | acceptance-review | `oms-ui/README.md` described the old Retry | fixed | Text corrected |
| F-7 | acceptance-review | After a filter change on a live blotter the status stays "connected"; the design table says "not live" | rejected | As before the ticket, no old rows are shown and no criterion asks for it; recorded in tasks.md and above |
| F-8 | acceptance-review | The comment `// AC-4` stood above the wrong test | fixed | Moved |
| F-9 | acceptance-review | The constant `REFUSED_FILTER` stood between instance fields | fixed | Moved to the other constant |

## Automated Evidence

`evidence/last-run.json`: 2026-12-27 16:50 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-ui | `npm --prefix frontend test` | 0 | 60 s |
| oms-ui | `npm --prefix frontend run lint` | 0 | 5 s |
| oms-ui | `./gradlew check` | 0 | 28 s |
| oms-streaming-service | `./gradlew check` | 0 | 175 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 7 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 2 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 7 s |

The working tree also held changes that do not belong to this ticket: `docker-compose.yml` and archive moves under `specs/`.

## Follow-ups

- None for the code. **When deploying: the streaming service first, then oms-ui.** Otherwise a refused filter is tried again every 48 s at most.
- The order detail dialog does not recover from a stream error.

## Verdict

Verdict: GOAL MET
