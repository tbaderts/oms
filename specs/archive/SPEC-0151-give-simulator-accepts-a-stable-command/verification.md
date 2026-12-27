# Verification — SPEC-0151: Give simulator accepts a stable command id

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The simulator's tests ran and passed in the latest `spec verify` (evidence/oms-exchange-simulator-1.log).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | The same message handled twice gives the same accept id, from order id and event id | `ExchangeEngineTest#acceptCarriesAnIdDerivedFromTheOrderEvent`; on the wire `CommandGatewayTest#acceptAndFillCarryTheGivenCommandId`, `ExchangeSimulatorKafkaIntegrationTest#unackOrder_producesAckThenSingleFill` | PASS |
| AC-2 | Accept ids differ per order and per event | `ExchangeEngineTest#acceptIdsDifferPerOrderAndPerEvent` | PASS |
| AC-3 | A fill's id follows its execId | `ExchangeEngineTest#fillCarriesAnIdDerivedFromItsExecId`, `#threeSlices_sendsThreeFillsWithDistinctExecIds`; on the wire `CommandGatewayTest#acceptAndFillCarryTheGivenCommandId`, `ExchangeSimulatorKafkaIntegrationTest#unackOrder_producesAckThenSingleFill` | PASS |
| AC-4 | The longest ids have at most 64 characters | `ExchangeEngineTest#derivedIdsFitTheCommandIdLimit` | PASS |
| AC-5 | Without an event id the accept still has a commandId | `ExchangeEngineTest#acceptWithoutAnEventIdHasNoDerivedId`, `CommandHeadersTest#answerWithoutItsOwnId_getsAFreshUuidAndTheCause` | PASS |
| AC-6 | A restarted simulator gives the same accept id | `ExchangeEngineTest#commandIdsAreDeterministicPerAnswer` | PASS |
| AC-7 | oms-core acknowledges a repeated accept over Kafka | In oms-core, unchanged by this ticket: `OrderLifecycleCommandProcessorTest#accept_repeatedCommandId_refusedAsDuplicate`, `CommandListenerTest#repeatOfAKeptTypeIsAcknowledged` (run for T-6, 2026-12-26 09:14Z); `DuplicateCommandIntegrationTest#acceptAppliesOnceAndRefusesRepeatAndNonUnack` (accept, REST) and `CommandLogKafkaIntegrationTest#duplicateFillCommandIdOnKafkaIsAcknowledged` (fill, Kafka, dead-letter topic empty) from the verify run of SPEC-0150 on the same oms-core code | PASS |

AC-7 is proven in parts: no single test sends the same accept twice over Kafka and reads the
dead-letter topic. The parts are the duplicate check for an accept, the listener's acknowledgement of a
repeat, and the whole Kafka path for a fill, which uses the same check.

## Goal Assessment

The goal is met. The accept's `commandId` is derived from the order event, so oms-core recognises the
accept of a replayed `oms_orders` record as a repeat and acknowledges it. The fill's `commandId` was
checked and now follows its `execId`. An accept that was never applied is not blocked by its stable id:
oms-core compares with applied events only.

Limits:

- **Fills of the `random` fill model can still differ on a replay.** After a restart the simulator draws
  a new plan. A fill with a new number can then be applied or, above the open quantity, be
  dead-lettered and hold the order. This was so before the ticket; see Follow-ups.
- The proposal calls 64 characters the limit of `commandId`. SPEC-0150 has since widened it to 255; the ids
  keep to 64.

Deviation: the ticket was implemented on `main`, not in a worktree as SPEC-0159's pilot (notes of
`tasks.md`).

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | PASS | The generated Avro classes are used as they are |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` edited |
| P-04 | Contracts evolve compatibly | N/A | No schema change; only a field's value |
| P-05 | Every state change is recorded in the event log | N/A | oms-core's event log is unchanged |
| P-06 | Kafka only through the transactional outbox | N/A | The simulator has no outbox; its `CommandGateway` sends as before |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database change |
| P-08 | Concurrency and idempotency are explicit | PASS | Accept and fill are idempotent by a derived id, unique per order and answer |
| P-09 | Commands and queries stay separate | N/A | No API change |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changed |
| P-11 | Layering and conventions | PASS | The engine derives the id and the sink carries it, as for the other answers |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | N/A | No error handling changed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a passing test; the new tests were seen failing first, except the one for a missing event id, which guards existing behaviour |
| P-15 | Observability | PASS | Log lines and counters of accept and fill unchanged |
| P-16 | Security | N/A | No authentication, authorization or secret involved |
| P-17 | Simplicity and dependencies | PASS | One parameter on two methods and one small method; no dependency |
| P-18 | Modules build standalone | PASS | The module's own `./gradlew check` passes |
| P-19 | Documentation follows behaviour | PASS | Six knowledge-base pages, `log.md` and the simulator's README updated; documentation checks pass |

## Independent Review

The spec-reviewer agent reviewed the ticket before the full verification. Verdict: goal met, on
condition that the full run is green. It found no fault in the code. The corrected texts were not reviewed again.

| Severity | Finding | Outcome |
|---|---|---|
| Major | The knowledge base said that a replay yields only duplicates; not true for the `random` fill model or a changed reference price | Fixed in `exchange-simulator.md`, `kafka-messaging.md` and `log.md` |
| Major | No result of `ExchangeEngineTest` on disk | Closed by the full run: all named tests are in its results |
| Minor | The tests cited for AC-7 leave a gap | Two integration tests added to the evidence; the rest of the gap is stated under the table |
| Minor | `message-api.md` said that a repeated id is retried and dead-lettered | Fixed |
| Minor | The simulator's README did not name the fill's id | Fixed |
| Minor | 64 is no longer the limit of `commandId` | Stated above |

## Automated Evidence

`evidence/last-run.json`, 2026-12-26T09:19Z: PASS.

| Module | Command | Exit | Tests |
|---|---|---|---|
| oms-exchange-simulator | `./gradlew check` | 0 | 170 (0 skipped), 0 failures |
| oms-knowledge-base | documentation checks | 0 | |

The run had the JVM's shared class archive off (`JAVA_TOOL_OPTIONS=-Xshare:off`), as for SPEC-0150.

## Follow-ups

- Make the `random` fill plan of an order repeatable after a restart, for example with a seed derived from the
  order id, so that a replay in the middle of an order's fills cannot leave it underfilled or held.

## Verdict

Verdict: GOAL MET
