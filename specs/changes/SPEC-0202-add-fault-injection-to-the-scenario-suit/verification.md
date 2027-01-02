# Verification — SPEC-0202: Add fault injection to the scenario suite

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Scenarios are in `mission-control/test/stack`; they ran on the real stack (evidence/stack-1.log, 19 of 19). Simulator tests: evidence/oms-exchange-simulator-1.log
and `build/test-results`. Vitest files are in `mission-control/test/server` (evidence/mission-control-2.log, 227 of 227).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Repeated answers count once | Scenario `answers that arrive twice count once` (FILLED 300, each `execId` once, no dead letter; a second order is cancelled after its repeats); `ExchangeEngineFaultTest#repeatsEachAnswerWithTheSameIds` | PASS |
| AC-2 | Lost fill, lost accept | Scenario `a lost fill leaves the order open and the venue refuses the cancel`; `ExchangeEngineFaultTest#losesTheFill`, `#losesTheAccept` | PASS |
| AC-3 | Fill before accept, redriven | Scenario `a fill before its accept is redriven`; `#sendsTheFillBeforeTheAccept` | PASS |
| AC-4 | Fill larger than the order | Scenario `a fill larger than the order is kept for an operator` (409 `key-held`, release, EXP); `#reportsMoreThanTheOrder` | PASS |
| AC-5 | Bust and correction by the venue | Scenarios `the venue busts its fill`, `the venue corrects its fill`; `#bustsItsFill`, `#correctsItsFill`; `VenueInstructionIntegrationTest#aBustAndACorrectionNameTheFill` | PASS |
| AC-6 | Broker outage | Scenario `orders survive a broker outage` (201, UNACK, FILLED, same start times, all versions) | PASS |
| AC-7 | Locked order | Scenario `a locked order refuses a request and keeps the venue's answer` | PASS |
| AC-8 | A load run survives | `RunEngine.test.ts` `a run survives a lost broker connection`; also the real run of 20 orders in the outage scenario | PASS |
| AC-9 | Every fault ends with the suite; no fault on a foreign stack | `stackFaults.test.ts` (failing body, SIGINT, SIGTERM and SIGKILL for outage and lock, four foreign stacks); `stackVerification.test.ts` (waits for the guard). By hand on the real stack (T-12 in `tasks.md`): the lock was gone after 0.2 s, the broker ran after 1.0 s | PASS |
| AC-10 | Contradicting instructions refused | `VenueInstructionControllerTest#refusesAnInstructionTheVenueCouldNotFollow`, `#refusesAFieldOutsideTheContract` (400, Problem+JSON, the engine is never called) | PASS |

## Goal Assessment

Met. The three faults that the goal names are there: a broker outage, a held database lock, and lost or repeated messages of the venue. So are the cases that SPEC-0200 and
SPEC-0196 left to this ticket: busts, corrections and wrong messages by the venue, and a load run that goes on after an outage. `spec verify` runs them for every change of the order flow.

oms-core kept each of its promises under these faults, so no defect was found.

Limits:
- The lost accept is proven inside the simulator only, as AC-2 asks.
- Repeated or lost answers to cancel and replace requests are out of scope by the approved proposal.
- That PostgreSQL drops the lock after an interruption was seen by hand; the automated test shows that the session's client ends.
- The faults of the stack stop the broker that everybody on this computer uses, for about 15 s.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-simulator-api.yml` |
| P-02 | Specification before code, generated models only | PASS | Contract first (T-2); the model is generated |
| P-03 | Never edit generated code | PASS |  |
| P-04 | Contracts evolve compatibly | PASS | Two optional fields |
| P-05 | Every state change is recorded in the event log | N/A | No change of oms-core code; the scenarios compare the event log |
| P-06 | Kafka only through the transactional outbox | N/A | No change of oms-core code; the simulator sends through its `CommandGateway` |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | Engine thread only; the ids of bust and correction come from the `execId` |
| P-09 | Commands and queries stay separate | N/A | The APIs of oms-core are unchanged |
| P-10 | State transitions go through the state machine and task pipeline | PASS | States change only through commands; the suite's SQL locks a row and deletes a hold |
| P-11 | Layering and conventions | PASS |  |
| P-12 | Jackson 3 only | PASS | No direct use of Jackson |
| P-13 | Errors and validation follow the framework specs | PASS | Problem+JSON from the existing handler |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | See the table of criteria |
| P-15 | Observability | PASS | `simulator.faults{fault}` on the dashboard; the log line names the fault |
| P-16 | Security | PASS | API off by default; the order id is a psql variable; no secret |
| P-17 | Simplicity and dependencies | PASS | No new dependency |
| P-18 | Modules build standalone | PASS | All consumers of the contract verified |
| P-19 | Documentation follows behaviour | PASS | Pages and READMEs updated |

## Reviews

Two rounds of the code review and the acceptance review, each on the ticket's own files. The security review was formally required only by a file of SPEC-0205, and ran on this
ticket's files.

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 5 |
| security-review | yes | 0 |
| acceptance-review | yes | 7 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | `correctedQty` allowed 14 digits; the Avro command holds 10, so a larger correction was dead-lettered after a 204 | fixed | Maximum 9999999999; `VenueInstructionContractTest` |
| F-2 | code-review | `lock.scenario.ts` raced the venue's 4 s delay on a busy computer | fixed | Delay 10 s |
| F-3 | code-review | The restart check failed when `kafka-exporter` ran, which restarts without a broker | fixed | `startTimes` leaves it out; unit test; design D12 |
| F-4 | code-review | A scenario that failed while its order was held left the order working and held | fixed | `end()` gives up the hold and expires the order; test in `stackScenario.test.ts`; design D11 |
| F-5 | code-review | Second round: reading the marker could fail when the guard deleted it in that moment, and then the restore was skipped | fixed | One read that allows for a missing file |
| F-6 | acceptance-review | No automated test of an interruption by SIGINT during the lock (AC-9) | fixed | SIGINT and SIGTERM cases in `stackFaults.test.ts` |
| F-7 | acceptance-review | The last repeated fill may not have been handled when the scenario of AC-1 ends | fixed | A second order is cancelled after its repeats, on the same partition |
| F-8 | acceptance-review | A first fix of F-3 checked fewer services than AC-6 says | fixed | All running containers but the broker and its exporter |
| F-9 | acceptance-review | The clean-up gave up a hold without a word | fixed | It warns; tested |
| F-10 | acceptance-review | The design gave the old maximum and did not mention the released hold | fixed | Contract Changes, D11, D12 |
| F-11 | acceptance-review | When the guard could not start the broker again, nobody learned it if the suite was gone | fixed | The reason stays in the marker file and `verify:stack` prints it; tests for both |
| F-12 | acceptance-review | Second round: that message could be about an earlier run | fixed | The text says so |

## Automated Evidence

`evidence/last-run.json`, 2027-01-02 10:25 UTC: **pass**, policy check PASS, all 13 commands with exit code 0.

- New in this run: oms-core `check` (1783 s; 2,356 tests, 0 failed, 5 skipped) and `stack` (214 s; 19 of 19 scenarios).
- Reused from the run that began 09:09 UTC, unchanged since: oms-contracts, oms-streaming-service, oms-exchange-simulator, oms-price-service, mission-control, oms-knowledge-base.
- That first run failed on oms-core only. No test failed; the test JVM crashed after 26 minutes (SIGSEGV in compiled code of Liquibase). Its cause is not known. This ticket changes no Java
  code of oms-core.

## Follow-ups

- If the test JVM of oms-core crashes again in the same place, look into it: OpenJDK 25.0.5.1+2, `liquibase.sqlgenerator.core.InsertGenerator.generateValues`.

## Verdict

Verdict: GOAL MET
