# Verification — SPEC-0114: Map rejectReason in the streaming order conversion

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Snapshot REJECTED order carries its rejectReason | `KafkaEventStreamProviderTest#snapshotCarriesRejectReason` (evidence/oms-streaming-service-1.log; oms-streaming-service/build/test-results/test/TEST-org.example.streaming.service.KafkaEventStreamProviderTest.xml, 25 tests, 0 failures) | PASS |
| AC-2 | Null rejectReason stays null, no placeholder | `KafkaEventStreamProviderTest#snapshotWithoutRejectReasonHasNone` (evidence/oms-streaming-service-1.log) | PASS |
| AC-3 | Snapshot and live (OrderMessageMapper) agree on rejectReason and sequenceNumber | `KafkaEventStreamProviderTest#snapshotAndLiveAgreeOnRejectReasonAndSequence` (evidence/oms-streaming-service-1.log) | PASS |
| AC-4 | Snapshot sequenceNumber = eventVersion (7/7; null/null) | `KafkaEventStreamProviderTest#snapshotSequenceNumberIsTheEventVersion` (evidence/oms-streaming-service-1.log) | PASS |
| AC-5 | Module check passes, no existing test changed | `./gradlew check` exit 0 in evidence/oms-streaming-service-1.log (`:test` executed, 98 tests, 0 failures); `git diff --stat` shows only additions in the test file | PASS |


## Goal Assessment

The Goal: a rejected order streamed to the blotter from the query snapshot had no reject reason, while the same order from Kafka had one. `convertQueryDtoToOrderDto` now maps `rejectReason`, and AC-1 and AC-3 prove the snapshot and live paths agree. Mapping `sequenceNumber` from `eventVersion` is a small extension, recorded in the proposal, that closes the same snapshot/live gap for the sequence. Out of scope on purpose: `avgPx` (blank on every streamed order) and the `securityType` mismatch, which are deferred to follow-ups. No material gap.


## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | N/A: no change in this area |
| P-02 | Specification before code, generated models only | PASS | Uses the generated query `OrderDto` getters; no hand-written model. |
| P-03 | Never edit generated code | N/A | N/A: no change in this area |
| P-04 | Contracts evolve compatibly | PASS | No contract change. The streaming `OrderDto` already had both fields; they are now filled instead of null. |
| P-05 | Every state change is recorded in the event log | N/A | N/A: no change in this area |
| P-06 | Kafka only through the transactional outbox | N/A | N/A: no change in this area |
| P-07 | Schema changes through new Liquibase changesets | N/A | N/A: no change in this area |
| P-08 | Concurrency and idempotency are explicit | N/A | N/A: no change in this area |
| P-09 | Commands and queries stay separate | N/A | N/A: no change in this area |
| P-10 | State transitions go through the state machine and task pipeline | N/A | N/A: no change in this area |
| P-11 | Layering and conventions | PASS | Two builder lines in the existing converter; no new class. |
| P-12 | Jackson 3 only | N/A | N/A: no change in this area |
| P-13 | Errors and validation follow the framework specs | N/A | N/A: no change in this area |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests written first; the AC-1, AC-3 and AC-4 tests failed before the fix. One test per AC, and all passed in the verify run. |
| P-15 | Observability | N/A | N/A: no change in this area |
| P-16 | Security | PASS | No change to entitlement filtering; the reject reason was already visible on the live path to the same subscribers. |
| P-17 | Simplicity and dependencies | PASS | Three production lines; no dependency. |
| P-18 | Modules build standalone | PASS | oms-streaming-service `./gradlew check` passes standalone. |
| P-19 | Documentation follows behaviour | PASS | FR-012 and `capabilities/real-time-streaming.md` updated; okf-check reports 0 errors. |

## Independent Review

spec-reviewer verdict: MET. It proved all 5 ACs and found no blocking or major findings.

1. Minor: in the first verify run Gradle reported `:test` UP-TO-DATE, so the evidence log did not show the tests running. **Fixed:** ran `cleanTest` and re-ran verify; `:test` now executes in the log (JUnit timestamp 08:34:38Z).
2. Process: `verification.md` was still the template and T-6 was unticked. Resolved by this document.

Also found while verifying: `okf-check` reported an error in ADR-007, from a link to SPEC-0097's design that broke when commit a2ec60f archived it. It is not this ticket's change; the link was repointed to `specs/archive/` and okf-check now reports 0 errors.


## Automated Evidence

`spec verify SPEC-0114` at 2026-12-09T08:35:03Z, result pass, fingerprint 216279aba4280467. The run covered module oms-streaming-service: `.\gradlew.bat check` exit 0 after 93 s, with `:test` executed (`evidence/oms-streaming-service-1.log`). Policy check: PASS, scope "changes since main (merge-base a2ec60f3)".


## Follow-ups

- `avgPx` is blank on every streamed order, and `securityType` does not match between the snapshot and live paths. Both are on the follow-up list for new tickets.


## Verdict

Verdict: GOAL MET
