# Verification — SPEC-0169: Remove blotter rows that leave the filter

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Service tests: JUnit reports of `oms-streaming-service`; UI tests: Vitest in `oms-ui`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A sent order that stops matching: one leave event with id and version, no other field | `KafkaEventStreamProviderTest#aRowThatStopsMatchingLeaves`; `KafkaEventStreamProviderTest#aRowSentLiveLeavesWithoutASnapshot`; `EntitledStreamIntegrationTest#aLeaveEventReachesTheClient` (evidence/oms-streaming-service-1.log) | PASS |
| AC-2 | The same for a busted fill and a status filter | `KafkaEventStreamProviderTest#aBustedFillLeavesAStatusFilter`; `EntitledStreamIntegrationTest#aLeaveEventReachesTheClient` (evidence/oms-streaming-service-1.log) | PASS |
| AC-3 | Nothing about rows never sent | `KafkaEventStreamProviderTest#nothingIsSaidAboutRowsNeverSent`; `FilteredRowsTest#nothingIsSentAboutARowNeverSent`; `EntitledStreamIntegrationTest#aLeaveEventReachesTheClient` (evidence/oms-streaming-service-1.log) | PASS |
| AC-4 | A change during the snapshot read counts after `SNAPSHOT_END` | `KafkaEventStreamProviderTest#aRowThatLeavesDuringTheSnapshotReadLeavesAfterIt`; `FilteredRowsTest#theNewestChangeDuringTheReadDecides`; `FilteredRowsTest#aChangeThatCrossesTheEndOfTheReadIsNotLost` (evidence/oms-streaming-service-1.log) | PASS |
| AC-5 | An older version does not bring a row back, a newer one does | `KafkaEventStreamProviderTest#anOlderVersionDoesNotBringARowBack`; StreamingBlotter.test.tsx "a row that leaves the filter goes, and comes back when it matches again" (evidence/oms-streaming-service-1.log, evidence/oms-ui-1.log) | PASS |
| AC-6 | The grid drops the row; paused or hidden, when released | StreamingBlotter.test.tsx "a paused or hidden blotter drops the row when it is released"; rowStore.test.ts "remove takes the row out of the grid with the next delta" (evidence/oms-ui-1.log) | PASS |
| AC-7 | 1 of 1, 2 of 2, 1 of 1 | StreamingBlotter.test.tsx "N of M follows rows that enter and leave"; StreamingBlotter.test.tsx "N of M follows fills that enter and leave" (evidence/oms-ui-1.log) | PASS |
| AC-8 | M is never smaller than N | StreamingBlotter.test.tsx "M is never smaller than N after a cut snapshot"; StreamingBlotter.test.tsx "M does not drift when uncounted rows enter a cut snapshot and leave" (evidence/oms-ui-1.log) | PASS |
| AC-9 | Without a filter as before; open dialogs keep their data | `KafkaEventStreamProviderTest#withoutAFilterNoRowLeaves`; `KafkaEventStreamProviderTest#withoutAFilterNoFillLeaves`; useLiveObject.test.tsx "ignores a leave event"; OrderExecutions.test.tsx "ignores a leave event" (evidence/oms-streaming-service-1.log, evidence/oms-ui-1.log) | PASS |

## Goal Assessment

A live blotter with a filter now does what the ticket asks: an order or fill that stops matching disappears, at once or when a
paused or hidden blotter is released, and comes back when it matches again. The service says so only for rows it sent to that
subscriber, and names nothing but the id and version. "Showing N of M" follows.

Two limits remain, both documented. After a snapshot cut at the limit M is an estimate. And a row leaves when the **live** filter
says it no longer matches; where that differs from the search (for example orderQty = 100), a row can leave wrongly until
SPEC-0170. The two tickets should be deployed together.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No OpenAPI or Avro change |
| P-02 | Specification before code, generated models only | N/A | No contract; the event classes are the service's own |
| P-03 | Never edit generated code | N/A | None touched |
| P-04 | Contracts evolve compatibly | PASS | The event type is additive; an older oms-ui logs it and goes on |
| P-05 | Every state change is recorded in the event log | N/A | Read side only |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema |
| P-08 | Concurrency and idempotency are explicit | PASS | One lock for each subscription, every change judged by version; the crossing of the two threads is tested |
| P-09 | Commands and queries stay separate | N/A | No command or query changes |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state changes |
| P-11 | Layering and conventions | PASS | One class in `service` next to `LateVersionFilter`; the controller is unchanged |
| P-12 | Jackson 3 only | PASS | No new JSON code |
| P-13 | Errors and validation follow the framework specs | N/A | No new error; the overflow error is the existing one |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests were written first and seen failing, also for the review findings |
| P-15 | Observability | PASS | DEBUG log with the id; the overflow counter also counts the filtered path |
| P-16 | Security | PASS | The entitlement is applied before `FilteredRows` sees an event; the leave event names ids and version only |
| P-17 | Simplicity and dependencies | PASS | One small class, no dependency |
| P-18 | Modules build standalone | PASS | No build file changed by this ticket |
| P-19 | Documentation follows behaviour | PASS | FR-025, Real-time Streaming, Streaming Service, Admin UI, the README and `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 9 |
| security-review | yes | 0 |
| acceptance-review | yes | 5 |

The code review ran three times, because the fixes of the first two rounds were more than a few lines; the fix after the third is one
line. The security review covered this ticket's files and found nothing. The acceptance review's verdict is MET, with five minor
findings.

The first round changed two details of the design: when a change is judged, and how M counts. The approach, the events and the
criteria are the same; the design's last decision records it.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A shown row could be forgotten after 200,000 other rows had passed through the filter, and then stayed on screen | fixed | Fixed test-first: shown rows and rows that left are bounded separately |
| F-2 | code-review | A number compared as text, or a field the live side lacks, makes a shown row leave | rejected | Confirmed, and named as a risk in the approved design. It is the subject of SPEC-0170; deploy the two together |
| F-3 | code-review | After a cut snapshot M fell to N while orders passed through the filter | fixed | Fixed test-first: a row that entered uncounted is not subtracted |
| F-4 | code-review | Later changes of a row that had left filled the buffer of a slow subscriber | fixed | Fixed test-first: a change is judged when it arrives |
| F-5 | code-review | A bust carries ExecType H and new quantities, so a fill leaves a filter on `execType` or `cumQty`, although the stored fill still matches | rejected | Confirmed, out of scope: SPEC-0170 AC-6 covers `execType`; its design has to cover the quantities, see Follow-ups |
| F-6 | code-review | Second round: a counted row that was evicted, updated and then left was not subtracted | fixed | Fixed test-first: the row store knows the evicted rows |
| F-7 | code-review | Second round: a redelivered fill could replace a stored one without a version | fixed | Fixed test-first: such a fill counts as the newest, as without a filter |
| F-8 | code-review | Third round: one row missing between two snapshot pages made a whole snapshot count as cut | fixed | Fixed test-first: decided by the limit |
| F-9 | code-review | Third round: after more than 100,000 evictions M is an estimate | rejected | Accepted limit of a bounded memory, as after a cut snapshot; stated in `ui/admin-ui.md` |
| F-10 | acceptance-review | A subscription with a filter can hold up to twice `max-pending` | fixed | Stated in `real-time-streaming.md`; memory stays bounded |
| F-11 | acceptance-review | The check for a whole snapshot ignored the server limit of 100,000 rows | fixed | Fixed test-first |
| F-12 | acceptance-review | Two comments in `KafkaEventStreamProvider` were inaccurate | fixed | Corrected |
| F-13 | acceptance-review | The design's Approach describes the first version | fixed | A note at its top points to what changed |
| F-14 | acceptance-review | The test for a returning row did not check its values | fixed | It checks the version now |

## Automated Evidence

`evidence/last-run.json`: 2026-12-27 10:52 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-streaming-service | `./gradlew check` | 0 | 124 s |
| oms-ui | `npm --prefix frontend test` | 0 | 56 s |
| oms-ui | `npm --prefix frontend run lint` | 0 | 4 s |
| oms-ui | `./gradlew check` | 0 | 34 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 6 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 2 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 7 s |

The working tree also held uncommitted changes of SPEC-0168; the policy warnings about Gradle files and `docker-compose.yml` are theirs.

## Follow-ups

- SPEC-0170's design must also cover the quantities of a bust record: `cumQty`, `leavesQty` and `avgPx` are the order's after the
  bust, while the stored fill keeps the venue's.
- `expectNoEvent` directly after `then(…)` in a StepVerifier does not see an event sent inside that `then`. Some older tests of
  `KafkaEventStreamProviderTest` end that way and prove less than they say.

## Verdict

Verdict: GOAL MET
