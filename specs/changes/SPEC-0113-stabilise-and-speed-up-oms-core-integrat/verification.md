# Verification — SPEC-0113: Stabilise and speed up oms-core integration tests

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

"Under load" is 8 busy-spinning threads, 8 of the laptop's 16 logical processors (requester decision,
2026-12-08). AC-1 and AC-2 ran on the final code.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Five named classes, 5 consecutive runs under load, 0 failures/errors/skips | `integration-load-harness.ps1`: 5/5 PASS, 27 tests each (OutboxNudge 3, PointerOutbox 7, Projection 4, Replica 8, TwoInstance 5), 223–226 s, 8/8 spinners alive (`evidence/t18-ac1-harness.log`, `t18-ac1-five-classes/summary.tsv`, run-n XML). Within them `TwoInstance#exactlyOneRelayLeaderAndTakeover` asserts handover ≤ `HANDOVER` (D12) and `OutboxNudge#commitIsPublishedWithoutWaitingForThePoll` asserts arrival before the next poll (D13). | PASS |
| AC-2 | Contention test alone, 10 consecutive runs under load; precondition established by the test | `TwoInstanceIntegrationTest#contentionLeavesNothingDeadLettered`: 10/10 PASS, 79–88 s (`evidence/t18-ac2-harness.log`, `t18-ac2-contention/`). `interleavedOrder` builds the out-of-version-order ids with up to 6 alternating fills and asserts it. The dead-letter check reads `commands-two.oms-core.DLT` (D14). | PASS |
| AC-3 | Only the wait helper sleeps; named `TestWindows` deadlines | `WaitDisciplineTest#onlyTheWaitHelperSleeps`, `#namedClassesUseTestWindowsDeadlines` passed in `gradlew check` (`evidence/oms-core-1.log`); the only `Thread.sleep(` is `Await.pause()` (reviewer's grep agrees) | PASS |
| AC-4 | ≤ 25 cached contexts, ≤ 18 instances | `integration-run-report.mjs` on the final verify run: 22 contexts, 18 instances (`evidence/t20-integration-run-report.txt`); the same in T-17 and both pre-fix T-20 runs | PASS |
| AC-5 | Full `integrationTest` wall time below the 845 s baseline (restated by the requester on 2026-12-08; the 720 s idle-machine goal is a follow-up) | Final code: **790 s** (`evidence/t20-integration-run-report.txt`, exit 1). Pre-fix code: 752 s and 743 s (`evidence/t20-pre-review-fixes/`). Only T-17 (earlier code) met it: 600 s. None of these ran on an idle machine as the proposal defines it: the compose stack was up (stopping it was refused by this session's permissions), and today a developer-cockpit dev server and a Playwright test server were running too. All are below the 845 s baseline; the requester accepted that on 2026-12-08. | PASS |
| AC-6 | Every baseline case ran once, none failed/errored/skipped; no retry | Run report: 502 of 502 baseline cases once, 0 failed/errored/skipped, no retry plugin or `@RetryingTest` (`evidence/t20-integration-run-report.txt`) | PASS |
| AC-7 | A wait past its deadline names the condition and deadline | `AwaitTest#untilNamesTheConditionAndTheDeadline`, `#holdsForNamesTheConditionAndTheWindow` passed in `gradlew check` (`evidence/oms-core-1.log`) | PASS |

## Goal Assessment

- **Stability is delivered.**
  - The five classes passed 5 runs in a row under the agreed load, and the contention test passed 10 in a row.
  - The contention test now builds its own precondition.
  - Every wait is a named condition wait.
  - No assertion was loosened beyond the requester's decisions D12 and D13.
- **Speed is only partly shown.**
  - Context starts went from 49 to 22.
  - Every final-code run took 743–790 s. That is faster than the 845 s baseline but over the agreed 720 s limit.
  - The one run within the limit (T-17, 600 s) was on earlier code.
- **The slowdown looks like the machine, not the code.**
  - The reviewer and I compared suite times with T-17. Context starts alone grew 176 s → 269 s (+53 %), spread evenly over every context and over unchanged classes.
  - The context and instance counts are the same.
  - None of the changes since T-17 adds start-up or happy-path work: `CONTAINER_START` is a timeout, `CUTOFF_LEAD` moves a cron time, and the scheduled reconciler and end of day are now off.
  - This is an explanation, not proof. AC-5 needs a run on an idle machine: compose stack down, cockpit and Playwright closed.
- **Requester decision (2026-12-08):** the result is accepted as it stands. AC-5 is restated as
  "below the 845 s baseline". The 720 s goal on an idle machine is now a follow-up.
- **The goal is met against the restated AC-5.**

## Policy Review

Every change is test-side (oms-core test sources and scripts) or documentation. Nothing under
`src/main`, `build.gradle`, contracts or migrations changed.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No API or model change |
| P-03 | Never edit generated code | N/A | No generated code touched |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | N/A | No production change |
| P-06 | Kafka only through the transactional outbox | N/A | Test producers only, as before |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change; tests create isolated databases |
| P-08 | Concurrency and idempotency are explicit | N/A | No production change; the contention test still covers it |
| P-09 | Commands and queries stay separate | N/A | No production change |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No production change; the interleaving fills go through `CommandDispatcher` |
| P-11 | Layering and conventions | PASS | Test-support base classes per world; ArchUnit tests in `org.example.oms.architecture` unchanged and passing |
| P-12 | Jackson 3 only | PASS | No `com.fasterxml.jackson.databind` introduced (policy check PASS) |
| P-13 | Errors and validation follow the framework specs | N/A | No production change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has an automated check. AC-5's run report fails the old 720 s limit, but 790 s is below the 845 s baseline that the requester accepted |
| P-15 | Observability | N/A | No production change |
| P-16 | Security | N/A | No production change; tests keep the local JWT issuer |
| P-17 | Simplicity and dependencies | PASS | Two scripts (PowerShell, node) and no new dependency (D11) |
| P-18 | Modules build standalone | PASS | `gradlew check` in oms-core exit 0 |
| P-19 | Documentation follows behaviour | PASS | `oms-knowledge-base/delivery/testing.md`: waiting rules, context worlds (including no background schedules), load harness (8 spinners) and run report; okf-check 0 errors |

## Independent Review

The spec-reviewer (2026-12-08) returned NOT MET with five findings:

1. **[blocking] AC-5 has no passing run on the final code.** Resolved by a requester decision on
   2026-12-08: AC-5 was restated to "below the 845 s baseline". The reviewer's analysis agrees the
   cause is machine state, not code. The idle-machine run is a follow-up.
2. **[major] `ReplayHarness` lost `oms.end-of-day.enabled=false` when it joined the Kafka-off world.**
   Fixed: the world now sets it, and the design records it.
3. **[minor] The interleaving bound of 4 fills did not guarantee a descending pair.** Fixed: the bound
   is now 6, and the D9 proof is corrected in the design.
4. **[minor] `TestCommands` also sets `request.timeout.ms` and `delivery.timeout.ms`, but the design
   didn't say so.** Fixed: recorded in the design.
5. **[minor] verification.md was unfilled.** Fixed: this document.

AC-1 and AC-2 were run again after fixes 2 and 3. The earlier passing runs are kept in
`evidence/t18-superseded-before-review-fixes/`.

The reviewer confirmed:
- ArchUnit and `WaitDiscipline` are not weakened;
- no assertion was loosened beyond D12 and D13;
- all three dead-letter checks read the right topic or group: TwoInstance `commands-two.oms-core.DLT`, ExpectedVersion
  `commands.oms-core.DLT`, and CommandErrorPolicy group `oms-spied`.

**Dead letters:** the corrected dead-letter checks found none.

The first T-20 verify also failed, on `QuerySearchVersion`: the scheduled reconciler ran inside a
resumed shared context. The fix is test-side (`evidence/t20-failed-reconciler-in-kafka-off-world/`).
It is not a production bug.

## Automated Evidence

`evidence/last-run.json`:
- run 2026-12-08T08:19Z, modules oms-core and oms-knowledge-base, result **pass**;
- policy check (changes since main, merge-base 91ea3eb7): PASS, 0 errors and 0 warnings;
- `./gradlew check` in oms-core: exit 0 in 867 s (`evidence/oms-core-1.log`).

The run report on those results (`evidence/t20-integration-run-report.txt`) passes every limit except
wall time (790 s).

## Follow-ups

- **AC-5 needs an idle machine.** Run `./gradlew -p oms-core integrationTest --rerun` and then
  `node oms-core/scripts/integration-run-report.mjs --baseline …`, with the compose stack, the
  developer-cockpit dev server and Playwright stopped. Keep the report as the AC-5 evidence.
- **On this laptop, wall time varies by about 30 %** with machine state: 600 s on 12-06 and 743–790 s on
  12-08, with the same counts. A 720 s limit has little margin against that. The requester may want
  the limit, or the "idle" definition, restated.

## Verdict

Verdict: GOAL MET

Every AC passes. AC-5 is judged as restated by the requester on 2026-12-08: the final code's 790 s
is below the 845 s baseline. The 720 s idle-machine run is still owed; it is listed under Follow-ups.
