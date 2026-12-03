# Verification — SPEC-0088: Clarify txNr as the published event sequence

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

PESIT is `oms-core/src/test/java/org/example/oms/integration/PublishedEventSequenceIntegrationTest`:
6 tests, 0 failures, in the oms-core `check` of the final verify run (evidence/oms-core-1.log).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Lifecycle publishes `eventId` 1..4 in order; each equals the `order_events.version` of its change; last equals `txNr` | `PESIT#lifecyclePublishesEventIdsOneToFourInOrder`. It reads `orders` from the earliest offset and keeps reading 2 s after the 4th record, then asserts the list (not a set) is `[1,2,3,4]`, equals the event versions, and that `txNr` is 4 | PASS |
| AC-2 | Execution and OrderExecution `orderVersion` equal the order message's `eventId` of the same change | `PESIT#executionRecordsCarryTheOrderMessagesEventId`. Per fill, both `orderVersion`s equal the `eventId` of the `OrderMessage` with the same cumQty, and the `Execution` versions are `[3,4]` | PASS |
| AC-3 | Refused command: no event, `txNr` unchanged, nothing published; next change is n+1 | `PESIT#refusedCommandsConsumeNoVersion`. The stale `expectedVersion` is refused with "Expected version n−1"; `OrderAcceptCmd` on a LIVE order is refused (reason names LIVE). Event count and `txNr` are unchanged, and after the next fill the topic list is exactly `[1..n+1]`, so the refusals published nothing | PASS |
| AC-4 | Two concurrent fills: versions n+1, n+2 exactly once each; final `txNr` n+2 | `PESIT#concurrentFillsPublishEachVersionOnce`. Fill B is shown to block on fill A's row lock (`assertFalse(fillB.isDone())`). Events are `[1..n+2]`, the topic list is `[1..n+2]` and `txNr` is n+2. The "retried loser" path: `OrderVersionIntegrationTest#concurrentWritersAppliedOnceThenRetried` (loser leaves no event, retry is n+2, log contiguous) and `#kafkaFillRetriedAfterAConflict`, both in the same oms-core check | PASS |
| AC-5 | Bust publishes the next version on `oms_orders` and `oms_executions` | `PESIT#bustPublishesTheNextVersion`. `txNr` is n+1, the order messages are exactly `[1..n+1]` with the last one being the bust's (cumQty back to 700), and the H `Execution` has `orderVersion` n+1 | PASS |
| AC-6 | `GET /api/query/orders/{orderId}`: `txNr` equals `eventVersion` | `PESIT#getOrderReportsTxNrEqualToEventVersion`: `$.txNr` = `$.eventVersion` = 3 | PASS |
| AC-7 | oms-contracts check passes (compat); field docs name `order_events.version`; `OrderDto.txNr` described | `SequenceFieldDocContractTest` (2 tests; red before the contract change, green after). `OrderMessageCompatibilityTest`, `ExecutionCompatibilityTest` and `OrderExecutionCompatibilityTest` are green. evidence/oms-contracts-1.log | PASS |
| AC-8 | okf-check no errors; glossary row names the four aliases; `CLAUDE.md` and `state-store.md` no longer say "optimistic locking" alone | `node tools/okf-check/okf-check.mjs oms-knowledge-base`: 0 errors (173 drift warnings on other pages). The glossary `txNr` row contains `eventId`, `orderVersion`, `eventVersion`, `aggregateVersion`. `grep "for optimistic locking" CLAUDE.md` and `grep "(optimistic locking)" state-store.md` find nothing | PASS |

## Goal Assessment

The Goal asked whether published entity events should carry the sequence number of the
transaction that changed the object, or whether a mechanism already does this. A mechanism does:
SPEC-0027 made `txNr` the order's event-log version.

This ticket answers the question in the place a consumer looks, the contracts. Every carrier of
the number is documented: `OrderMessage.eventId`, `Execution` / `OrderExecution.orderVersion` and
the query API's `txNr`. End-to-end tests now pin down the guarantees a consumer relies on:

- it starts at 1 and rises by exactly 1 per change;
- the order message and the execution messages of one change share it;
- refusals and races leave no gaps or repeats;
- a bust takes the next number;
- the query API reports the same number.

The knowledge base and `CLAUDE.md` no longer describe `txNr` as a locking field only.

Left out on purpose, and recorded as deferred in the proposal:
- renaming the four names (`txNr`, `aggregateVersion`, `eventId` / `orderVersion`, `eventVersion`)
  to one, which is breaking under P-04;
- making `eventId` non-nullable;
- the UI label "Transaction Number".

The requester's suspicion that `txNr` "isn't used properly" turned out to be a naming and
documentation problem, not a behaviour problem. No test exposed a sequence break, so no production
code changed. I believe the requester would agree the question is answered and the mechanism made
explicit.

## Policy Review

The diff reviewed is SPEC-0088's files only. The working tree also holds other tickets' uncommitted
changes (SPEC-0087: `OrderIds`, `AssignOrderIdTask`, `BuildMarketOrderTask`, `execution.md`,
`order.md`; and `oms-exchange-simulator/build.gradle`). Those are not part of this ticket.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-contracts/src/main/{avro,openapi}` changed; R01 clean |
| P-02 | Specification before code, generated models only | PASS | Contract change (T-2) before the tests that depend on the regenerated jar; no hand-written models |
| P-03 | Never edit generated code | PASS | Regenerated with `./gradlew clean build` |
| P-04 | Contracts evolve compatibly | PASS | Avro `doc` and OpenAPI `description` text only; the three compatibility tests against `compat/` are green |
| P-05 | Every state change is recorded in the event log | PASS | No new state change; the tests tie published versions to `order_events.version` |
| P-06 | Kafka only through the transactional outbox | PASS | No publishing code; tests only consume; R04 clean |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database change |
| P-08 | Concurrency and idempotency are explicit | PASS | AC-3 and AC-4 tests cover refusals and concurrent fills |
| P-09 | Commands and queries stay separate | PASS | Query API only read |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition change |
| P-11 | Layering and conventions | PASS | Test on the `AbstractOrderTreeIntegrationTest` base, following `OrderVersionIntegrationTest` and `OrderExecutionPublicationIntegrationTest` |
| P-12 | Jackson 3 only | PASS | No Jackson imports added; R03 clean |
| P-13 | Errors and validation follow the framework specs | N/A | No error or validation change |
| P-14 | Test first, every AC proven by an automated test | PASS | Contract test seen red first. Integration tests characterise existing behaviour (green on first run, as the plan noted). R07 warns that oms-streaming-service changed without a test: the change is one comment |
| P-15 | Observability | N/A | No new flow |
| P-16 | Security | N/A | Nothing at an input boundary; R09 clean |
| P-17 | Simplicity and dependencies | PASS | No dependency or build change by this ticket. R10's `oms-exchange-simulator/build.gradle` warning is another ticket's uncommitted change |
| P-18 | Modules build standalone | PASS | `./gradlew check` green in oms-contracts and every consumer (see Automated Evidence) |
| P-19 | Documentation follows behaviour | PASS | glossary, state-store, message-api ("Order sequence"), `CLAUDE.md`; `order.md` cross-checked, already accurate |

## Independent Review

The spec-reviewer agent's verdict was **MET**, with every AC proven, all policies PASS or N/A, and
no goal gap. Its findings, all minor:

1. **The AC-3 outbox-row assertion proves little, because the relay deletes published rows.**
   Fixed. The assertion is removed, and the topic check (`[1..n+1]` exactly) is the stated proof.
   The refusals are now asserted with their reasons (`refusedWith(..., "Expected version n-1")`,
   `"LIVE"`) instead of only `instanceof Refused`.
2. **AC-4's "retried loser" and the doc's "lost race stages nothing" are not exercised by the new
   test.** Resolved by evidence: `OrderVersionIntegrationTest#concurrentWritersAppliedOnceThenRetried`
   and `#kafkaFillRetriedAfterAConflict` cover that path and ran green in the same oms-core check.
   They are cited under AC-4.
3. **AC-5 does not show that the n+1 message is the bust's.** Fixed: it now asserts the last order
   message has cumQty 700, the value after the bust of the 300 fill.
4. **Duplicates are detected only within the 2 s settle window.** Accepted. It matches the design's
   scope (no relay failure injected), and message-api.md documents redelivery as the only source of
   repeats.
5. **verification.md was unfilled and evidence was pending.** Resolved by this document and the
   final verify run.

The edits for findings 1 and 3 came after the first verify run. The class was rerun (6/6 green), and
`spec verify` was run again for fresh evidence.

## Automated Evidence

Final `spec verify SPEC-0088`, finished 2026-12-02T14:34:38Z (`evidence/last-run.json`): **PASS**.

- **Policy check** (changes since merge-base `321d6cfa`): PASS, with two warnings:
  - R07: oms-streaming-service changed without a test; the change is a comment only.
  - R10: `oms-exchange-simulator/build.gradle` is another ticket's change.
- **Module checks** (`.\gradlew.bat check`, each exit 0):

  | Module | Time | Log |
  |---|---|---|
  | oms-contracts | 2 s, up to date after the earlier green clean build | evidence/oms-contracts-1.log |
  | oms-core | 895 s; PESIT 6/6 at 14:29:55Z in this run | evidence/oms-core-1.log |
  | oms-streaming-service | 5 s | evidence/oms-streaming-service-1.log |
  | oms-exchange-simulator | 3 s | evidence/oms-exchange-simulator-1.log |
  | oms-price-service | 3 s | evidence/oms-price-service-1.log |
- **The first run** (before the review fixes) was also PASS in every module. It ran the downstream
  modules against the regenerated contracts in full: streaming 69 s, simulator 131 s.

## Follow-ups

- Optional rename to a single name (e.g. `version`), deprecation of the query API's `txNr`, and the
  UI label "Transaction Number". Breaking or cosmetic; deferred in the proposal.
- `specs/tools/spec.mjs` `hookPreTool` applies the "early stage" edit block from any autopilot
  ticket to the whole repository, so parallel sessions block each other (SPEC-0089 blocked this
  ticket's implementation). Scope it to the session's own ticket or its modules.

## Verdict

Verdict: GOAL MET
