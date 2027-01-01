# Verification — SPEC-0200: Add a control API to the exchange simulator

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

"stack" is a scenario of `mission-control/test/stack/venue.scenario.ts` on the running stack (evidence/stack-1.log). `EEI` is `ExchangeEngineInstructionTest` (20 tests), in
evidence/oms-exchange-simulator-1.log with the other Java tests. All ran in the `spec verify` run below, none was skipped.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Reject with the given reason | stack `the venue rejects an order with the instructed reason`; `EEI#rejectsWithTheInstructedReason` | PASS |
| AC-2 | Fill 100 of 300, rest open, cancel on request | stack `a partly filled order is cancelled on request`; `EEI#fillsOnlyTheInstructedQuantity`, `#fillQtyZeroLeavesTheOrderOpen`, `#moreThanTheOrderFillsItCompletely` | PASS |
| AC-3 | Fill 100, then the venue cancels the rest | stack `the venue cancels the rest of a partly filled order`; `EEI#cancelsTheRest`, `#immediateOrCancelKeepsNothingOpen` | PASS |
| AC-4 | No answer before the delay; others do not wait; a finished order is never answered | stack `a late answer holds up no other order`; `EEI#answersOnlyAfterTheDelay`, `#otherOrdersDoNotWait`, `#aFinishedOrderIsNeverAnswered`, `#aCancelRequestDuringTheDelayIsAnsweredAfterTheAccept` | PASS |
| AC-5 | Only its own order, and only once | `EEI#anotherOrderOrSessionIsUnaffected`, `#aRedeliveredOrderIsNotAnsweredAgain`, `#anOrderRedeliveredDuringTheDelayIsAnsweredOnce`; over Kafka `VenueInstructionIntegrationTest#theInstructedOrderOnly` | PASS |
| AC-6 | 400 and 409 with Problem+JSON | `VenueInstructionControllerTest` (34 tests); `VenueInstructionIntegrationTest#refusesAnInvalidInstruction`, `#theInstructedOrderOnly` (409); `EEI#refusesAnInstructionForAReceivedOrder` | PASS |
| AC-7 | 404 when off; the suite names service and setting | `SimulatorMetricsIntegrationTest#controlApiIsOffByDefault`; `stackPreflight.test.ts` and `stackSuite.test.ts`, the cases marked SPEC-0200 AC-7 (evidence/mission-control-2.log, run again with names after it) | PASS |
| AC-8 | Counter rises by 1; log line with `orderId` | `VenueInstructionIntegrationTest#theInstructedOrderOnly` (reads `/actuator/metrics`); `EEI#countsAndLogsAUsedInstruction` | PASS |

## Goal Assessment

The goal asks for an API through which a scenario tells the venue to reject, delay, partially fill or cancel a given order. All four work on the
running stack, alone and combined, and the suite has a scenario for each. New scenarios need one more argument to `s.create`.

Left out on purpose, as approved in the proposal: an instruction for an order that the venue already has, and the faults of the fault injection
ticket. That ticket can build on this API for a venue that refuses or answers late.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | `oms-simulator-api.yml` is only in oms-contracts |
| P-02 | Specification before code, generated models only | PASS | Model and interface are generated; the contract was the first task |
| P-03 | Never edit generated code | PASS |  |
| P-04 | Contracts evolve compatibly | PASS | A new file; no existing contract changed |
| P-05 | Every state change is recorded in the event log | N/A | No production code of oms-core changed; only a dashboard |
| P-06 | Kafka only through the transactional outbox | N/A | oms-core is unchanged; the simulator sends through its `CommandGateway` as before |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database change |
| P-08 | Concurrency and idempotency are explicit | PASS | Engine thread only; an instruction is used once; command ids stay stable; redelivery is tested |
| P-09 | Commands and queries stay separate | N/A | The APIs of oms-core are unchanged |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state changes outside oms-core |
| P-11 | Layering and conventions | PASS | Thin controller over the engine; the generated model is used directly (D2) |
| P-12 | Jackson 3 only | PASS | No direct use of Jackson |
| P-13 | Errors and validation follow the framework specs | PASS | Problem+JSON with `urn:oms:error:*` for 400, 409 and 500 |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a test. Most slices had a failing test first; for T-2, T-5 and T-6 test and code were written together |
| P-15 | Observability | PASS | Counter, dashboard, log line with `orderId` |
| P-16 | Security | PASS | Off unless the setting is exactly true; input limits; no secrets |
| P-17 | Simplicity and dependencies | PASS | The plugin and the validation starter are recorded in D7, the Compose setting in D3 |
| P-18 | Modules build standalone | PASS | All affected modules and consumers passed on their own |
| P-19 | Documentation follows behaviour | PASS | Eleven knowledge base pages, one of them new, and two READMEs |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 2 |
| security-review | n/a: `spec step` printed "not required: no security-relevant path is changed" | 0 |
| acceptance-review | yes (two rounds) | 5 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | The API, which has no login, was turned on by any value but `false`, also by an empty one | fixed | `havingValue = "true"`; `VenueInstructionControllerTest#onlyTrueTurnsTheApiOn` failed before |
| F-2 | code-review | An instruction answered with 500 after the time limit could still be stored later | fixed | The engine task is cancelled when the caller gives up; `ExchangeEngineInstructionTest#anInstructionWhoseCallerGaveUpHasNoEffect` failed before |
| F-3 | acceptance-review | The new metric was on no dashboard, so `DashboardMetricCoverageTest` of oms-core failed | fixed | Added to the dashboard OMS Overview (T-11, D11) |
| F-4 | acceptance-review | The report of the scenarios was older than the final code | fixed | The scenarios ran again in the `spec verify` run below |
| F-5 | acceptance-review | `answersOnlyAfterTheDelay` timed the first fill, not the accept | fixed | It times the first answer of any kind |
| F-6 | acceptance-review | A 500 of the API was not Problem+JSON | fixed | Handler for `IllegalStateException`; `#answers500WhenTheEngineDoesNotAnswer` |
| F-7 | acceptance-review | Second round: the 500 was documented for POST only | fixed | Added to GET and to the knowledge base page |

## Automated Evidence

`spec verify` on 2027-01-01 passed: 13 commands, all with exit code 0, nothing reused from an earlier run.

| Module | Commands | Time |
|---|---|---|
| oms-contracts | `./gradlew check` | 10 s |
| oms-core | `./gradlew check`, with the integration tests | 1785 s |
| oms-streaming-service | `./gradlew check` | 241 s |
| oms-exchange-simulator | `./gradlew check` | 155 s |
| oms-price-service | `./gradlew check` | 19 s |
| mission-control | `npm run typecheck`, `npm test` (198 + 12 tests) | 72 s |
| stack | `npm run verify:stack` (11 of 11 scenarios, 13 s) | 164 s |
| oms-knowledge-base | five documentation checks | 21 s |

Policy check: PASS, with three warnings (R10) about build changes, which the design records.

## Follow-ups

- Fault injection: a broker outage, a held database lock, lost or repeated messages of the venue. No ticket yet.

## Verdict

Verdict: GOAL MET
