# Verification — SPEC-0197: Add a cross-service scenario suite to mission-control

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The `*.test.ts` files ran in the `npm test` of `spec verify` (`evidence/mission-control-2.log`). The scenarios need the
stack, so they are not part of it; their runs are under Automated Evidence.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Twice in a row, all pass, exit 0 | Live: `npm run test:stack && npm run test:stack`, 7 of 7 both times, exit 0. Three such pairs here, one more by the acceptance reviewer | PASS |
| AC-2 | An unmet expectation fails and explains | `stackSuite.test.ts`: `an unmet expectation fails the command and prints the order's history` (child process, exit 1). Exact text: `stackScenario.test.ts`: `fails with the scenario, the expected and seen values, the order and its history` | PASS |
| AC-3 | A missing service: named, within 15 s, no command | `stackSuite.test.ts`: `a service that does not answer ends the suite before any command`, `a broker that accepts the connection and stays silent…`. One case per service in `stackPreflight.test.ts`. Seen live on 2026-12-31: a Keycloak without an answer was named and no command sent | PASS |
| AC-4 | An active load run: named, no command | `stackSuite.test.ts`: `an active load run ends the suite before any command`; `stackPreflight.test.ts`: the five `Mission Control` cases | PASS |
| AC-5 | The six outcomes at the simulator | Live: `fills.scenario.ts` (3), `requests.scenario.ts` (2), `refusals.scenario.ts`: `the venue rejects a limit order outside its collar` | PASS |
| AC-6 | A repeated client order id: 400, one order | Live: `refusals.scenario.ts`: `a repeated client order id is refused` | PASS |
| AC-7 | No gap; query API equals the last message | Live: `checkConsistency` ran for every order of every scenario. That it finds faults: the six `consistency (AC-7)` cases in `stackScenario.test.ts` | PASS |
| AC-8 | `npm test` needs no stack and starts no scenario | `test/repo/stackSuite.test.ts`: `npm test starts no scenario`. `npm test` passed in `spec verify` while all services of the suite were stopped | PASS |

## Goal Assessment

The goal is met. Seven scenarios send commands to the running stack and check order states, events and executions; one
command runs them and exits non-zero on a failure. The API Explorer stays in the developer cockpit, and the Software
Factory page says so. Fault injection, the simulator control API and the `stack` verify module are left for later, as the
goal asks.

Limits the requester should know:
- Nothing runs the suite automatically yet. Until the `stack` verify module exists, someone has to start it.
- On this laptop it needs the observability containers off. With the whole stack running, Docker ran out of memory, and
  the suite refused to start.
- The scenarios ran against the images present on this machine. They were not rebuilt for this ticket, which changes no
  service.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Tests read the Avro files from `oms-contracts`; no copy |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | N/A | No generated code touched |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | PASS | No state change added; the suite compares the event log with Kafka |
| P-06 | Kafka only through the transactional outbox | PASS | The suite only reads Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database change |
| P-08 | Concurrency and idempotency are explicit | PASS | New `commandId` per command; repeats dropped by version |
| P-09 | Commands and queries stay separate | PASS | Commands to the command API, checks through the query API |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Orders change only through commands, the clean-up included |
| P-11 | Layering and conventions | PASS | `layers.test.ts` passes; `src` imports nothing from `test` |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | No API of ours changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each part had a failing test first; the scenarios are tests themselves |
| P-15 | Observability | N/A | No new flow in a service; a failure names the order id |
| P-16 | Security | PASS | Only hosts in `MC_ALLOWED_HOSTS`; secrets only from `roleTokens`, none printed |
| P-17 | Simplicity and dependencies | PASS | No new dependency; one method added and one check corrected in `src` |
| P-18 | Modules build standalone | PASS | Type check and tests need no stack |
| P-19 | Documentation follows behaviour | PASS | Five pages and the README updated; okf-check and docs-check report 0 errors |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes (two rounds, level medium) | 4 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 4 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | An order whose create timed out was neither ended nor shown | fixed | It is looked up on Kafka by its client order id, then ended; if it is not found, a warning says so. `stackScenario.test.ts`: `finds and ends an order whose create got no answer`, `warns when such an order cannot be found` |
| F-2 | code-review | An error in a waiting check could reach the Kafka reader and break later scenarios | fixed | It goes to the caller only. `stackRecords.test.ts`: `gives an error of the waiting check to its caller only…` |
| F-3 | code-review | Vitest's 120 s limit could cut a slow scenario off before its own text and clean-up | fixed | The limit is 600 s, above the sum of a scenario's own limits |
| F-4 | code-review | Second round: the fix of F-1 took the first order for a repeated one whose create got no answer | fixed | Known orders are skipped. `stackScenario.test.ts`: `does not take the first order for a second one…` |
| F-5 | acceptance-review | Blocking: a broker that accepts the connection and stays silent held the suite for 32 s (AC-3) | fixed | `checkKafka` sets a request limit and no longer waits for the disconnect. `stackSuite.test.ts`: `a broker that accepts the connection and stays silent ends the suite in time as well`, 31 s before the fix |
| F-6 | acceptance-review | The Kafka part of AC-6 assumes one partition | fixed | Comment and design name the query API search as the main proof |
| F-7 | acceptance-review | `updated` of the Software Factory page was not set at the last edit | fixed | Set |
| F-8 | acceptance-review | The design named `Scenario.ts` and left out the lookup of F-1 | fixed | Name corrected in design and tasks; D10 added |

## Automated Evidence

`spec verify` on 2027-01-01: PASS (`evidence/last-run.json`), policy check without errors or warnings.

| Module | Commands | Result |
|---|---|---|
| mission-control | `npm run typecheck`, `npm test` (150 + 11 tests) | exit 0 |
| oms-knowledge-base | okf-check, check-kb-refs, docs-check and the tests of these tools | exit 0 |

Two earlier runs failed, neither on a criterion of this ticket:
- **`App.test.tsx`** read the event stream before the view had opened it. A race in the test, now fixed.
- **`LoadGenerator.test.ts`** had a send 61 ms late, with a limit of 50 ms, while the stack was running on the same
  machine. Unchanged code; with the services stopped it passed three times in a row, and then in `spec verify`.

**Live runs** on 2027-01-01 on the compose stack with oms-core, exchange-simulator, price-service, keycloak, broker,
schema-registry and PostgreSQL. The last pair ran on the final code of the suite:

```
exit 0
      Tests  7 passed (7)
   Duration  5.28s
      Tests  7 passed (7)
   Duration  4.53s
```

After the first 24 orders, none was left working: 3 FILLED, 6 CXL, 3 REJ, 12 EXP.

## Follow-ups

- The `stack` verify module, so that `spec verify` runs the scenarios.
- The simulator control API and fault injection.
- `LoadGenerator.test.ts` fails on a busy machine; run `spec verify` with the stack stopped.

## Verdict

Verdict: GOAL MET
