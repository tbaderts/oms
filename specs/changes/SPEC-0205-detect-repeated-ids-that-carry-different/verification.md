# Verification — SPEC-0205: Detect repeated ids that carry different content

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests ran and passed in the `spec verify` run of 2027-01-02 (evidence/oms-core-1.log; counts from `oms-core/build/test-results`).
`CRIT` stands for `ConflictingRepeatIntegrationTest`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Same `execId`, other quantity or price: dead-lettered, held | `CRIT#sameExecIdWithOtherQuantityOrPriceIsDeadLettered`: one dead letter of `VenueFactRefusedException`, one attempt, both values in the reason, the hold; `DeduplicateExecutionTaskTest#refusesAnotherQuantityOrPriceAsAConflict` | PASS |
| AC-2 | Same `commandId`, new `execId`: dead-lettered, held | `CRIT#newExecIdUnderAUsedCommandIdIsDeadLettered`, `CRIT#fillWhoseCommandIdIsOnTheClientOrderIsDeadLettered`, `DeduplicateCommandTaskTest` | PASS |
| AC-3 | The same fill: acknowledged | `CRIT#sameFillAtAnotherScaleIsAcknowledged` (REST, then Kafka, same and new `commandId`), `CRIT#storedFillUnderTheCommandIdOfAnotherFillIsAcknowledged` | PASS |
| AC-4 | The original fill after a bust or correction: acknowledged | `CRIT#originalFillAfterABustOrCorrectionIsAcknowledged` | PASS |
| AC-5 | Other commands: venue fact dead-lettered, request refused and acknowledged | `CRIT#venueFactUnderAUsedCommandIdIsDeadLettered`, `CRIT#requestWithOtherContentIsRefusedAndAcknowledged`, `CommandContentTest` for each command type | PASS |
| AC-6 | Only header fields differ: a repeat | `CRIT#otherHeaderValuesAreARepeat`, `CommandContentTest` | PASS |
| AC-7 | REST 409 `conflicting-repeat`; a true repeat keeps `duplicate-command` | `DuplicateCommandIntegrationTest#conflictsOverRestAre409ConflictingRepeat`, `CommandControllerWebMvcTest#conflictingRepeatIs409`, `GlobalExceptionHandlerTest#aConflictingRepeatIsItsOwnProblem` | PASS |
| AC-8 | Nothing changed, a `REFUSED` row with the reason | Asserted in every conflict test of `CRIT` (version, `cumQty`, executions, events, outbox, command log) and of `DuplicateCommandIntegrationTest` | PASS |

## Goal Assessment

Met. Both losses that the goal names are now dead-lettered with a reason, and their order tree is held: a fill with a used `execId`
and another quantity or price, and a new fill under a used `commandId`. A true repeat is still acknowledged.

- **Reproduced first:** before the fix the 5 conflict tests of `ConflictingRepeatIntegrationTest` failed, because the message was
  acknowledged, and the 3 repeat tests passed. The log of that run was not kept, so this rests on the record in `tasks.md` (T-2).
- **The reviews' fix (F-1, F-3):** without it `DeduplicateCommandTaskTest` had exactly the two new cases failing; with it all pass.
- **Beyond the goal:** an id that another order of the tree holds is a conflict too (Decision 5).
- **Left out on purpose:** a hold can still be ended only by a redrive or by SQL (SPEC-0203), and a create is recognised by its
  `clOrdId` alone. In the `random` fill model the simulator can reuse a fill number with another quantity after a restart; that is now
  dead-lettered and holds the order, where it was ignored before.

## Policy Review


| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS |  |
| P-02 | Specification before code, generated models only | PASS |  |
| P-03 | Never edit generated code | PASS |  |
| P-04 | Contracts evolve compatibly | PASS | One more problem type under the existing 409 |
| P-05 | Every state change is recorded in the event log | PASS | A conflict changes no state; it has a `REFUSED` command-log row |
| P-06 | Kafka only through the transactional outbox | PASS | No new publishing |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | Lookups run under the tree lock; the unique keys stay the safety net |
| P-09 | Commands and queries stay separate | PASS |  |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Pipeline order unchanged |
| P-11 | Layering and conventions | PASS |  |
| P-12 | Jackson 3 only | PASS | `CommandContent` uses `tools.jackson` |
| P-13 | Errors and validation follow the framework specs | PASS | RFC 7807 problem of its own |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | See Goal Assessment for the failing runs |
| P-15 | Observability | PASS | One WARN line with the reason; existing metric and alert |
| P-16 | Security | PASS | Bound parameters. The reason can show an earlier value to a caller without read access to the account (TD-34, known) |
| P-17 | Simplicity and dependencies | PASS | No dependency; four copies of the refusal code became one |
| P-18 | Modules build standalone | PASS | All consumers of `oms-contracts` built and tested |
| P-19 | Documentation follows behaviour | PASS | 16 pages, listed in the design; F-2 and F-4 corrected the last four |

## Reviews


| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 1 |
| security-review | yes | 0 |
| acceptance-review | yes (two rounds) | 5 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A fill that is booked, resent under the `commandId` of another fill, was a conflict: dead-lettered and its tree held | fixed | `DeduplicateCommandTask` looks up the stored fill before it marks a conflict; `DeduplicateCommandTaskTest`, `ConflictingRepeatIntegrationTest#storedFillUnderTheCommandIdOfAnotherFillIsAcknowledged` |
| F-2 | acceptance-review | `exchange-simulator.md` said that a replayed fill number is a duplicate whatever its quantity | fixed | The page names the conflict and the hold; added to the design's page list |
| F-3 | acceptance-review | A new fill under a used `commandId` was still lost when the stored command cannot be read | fixed | `DeduplicateCommandTask` checks the stored executions; `DeduplicateCommandTaskTest#aFillThatIsNotStoredIsAConflictEvenWithoutADifference` |
| F-4 | acceptance-review | Three pages and two Javadocs knew only the repeat | fixed | `event-log.md`, `message-api.md`, `validation-engine.md`, `OrderEventAppender`, `DuplicateCommandException`. The Avro doc of `commandId` stays: the design excludes Avro changes |
| F-5 | acceptance-review | Garbled comment in `CommandLogKafkaIntegrationTest` | fixed | Reworded |
| F-6 | acceptance-review | The flowchart and the risk section of `design.md` still sent every unreadable stored command to "repeat" | fixed | Both say "a fill: only if it is stored" |

## Automated Evidence

`evidence/last-run.json`, 2027-01-02 09:07 UTC: **pass**, nothing reused; policy check without errors or warnings.

| Module | Command | Exit | Seconds |
|---|---|---|---|
| oms-contracts | `./gradlew check` | 0 | 10 |
| oms-core | `./gradlew check`, integration tests included | 0 | 1967 |
| oms-streaming-service | `./gradlew check` | 0 | 241 |
| oms-exchange-simulator | `./gradlew check` | 0 | 4 |
| oms-price-service | `./gradlew check` | 0 | 20 |
| stack | `npm run verify:stack`, 19 of 19 scenarios | 0 | 224 |
| oms-knowledge-base | okf-check, check-kb-refs, docs-check and their tests | 0 | 23 |

The checkout also held the uncommitted changes of SPEC-0202 (simulator, its contract, mission-control), so the run covers both. They are
not part of this ticket's commit; CI runs on the commit alone.

## Follow-ups

- SPEC-0203: show held orders and release them with an audit record. Conflicts can make holds a little more frequent.
- TD-34: commands do not check the caller's account. Closing it also closes the small disclosure noted under P-16.

## Verdict

Verdict: GOAL MET
