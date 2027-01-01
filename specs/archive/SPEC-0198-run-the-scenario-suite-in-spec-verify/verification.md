# Verification — SPEC-0198: Run the scenario suite in spec verify

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Logs are in `evidence/`. SV is `mission-control/test/server/stackVerification.test.ts` (mission-control-2.log), SM is
`specs/tools/stack-module.test.mjs` (spec-tooling-1.log, tests 286 to 291).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Six modules bring in `stack`, the others do not | SM "the modules of the order flow bring in the stack, the others do not" | PASS |
| AC-2 | A failing scenario fails the run and is named | SM "a failing stack fails the run"; SV "a failing scenario is the exit code", with the output shown in the log; `stackSuite.test.ts` "an unmet expectation fails the command…" prints the scenario's name | PASS |
| AC-3 | The scenarios meet the current code | SV "builds jars and images before it starts anything", "a service that already runs is started again…", "deletes the jars of earlier builds…". Live on 2027-01-01 with an outdated oms-core image, container stopped and running: both times the container held the jar of `build/libs` afterwards (same SHA-256). These two runs were made before the changes D10 to D16; the final command ran live in `stack-1.log` | PASS |
| AC-4 | A stack that cannot run fails with the cause, no command sent | SV group "ends before any command is sent" (14 cases) and the real command without Docker and without Gradle | PASS |
| AC-5 | Only what was started is stopped | SV group "stops only what it started" and the real command with SIGINT, SIGTERM, SIGHUP; live: the same services ran before and after each run | PASS |
| AC-6 | Nothing runs beside the stack | SM "the stack runs alone…", "in one checkout a second run waits for the stack", "two worktrees take turns with the stack"; SV "a second run waits until the first has restored". Limit after a run that was ended by force: F-17 | PASS |
| AC-7 | An unchanged result is reused | SM "an unchanged stack is reused, a changed one runs again"; and the second `spec verify` of this ticket reused `stack` | PASS |
| AC-8 | Timing test and scenarios pass in one run | First `spec verify`, with only the databases running: mission-control-2.log (3 files with `LoadGenerator.test.ts` passed, started 09:41 UTC), then stack-1.log (7 of 7 scenarios, started 09:42 UTC). That run failed in spec-tooling only; the second run reused both results | PASS |

## Goal Assessment

The goal is met. `spec verify` starts the scenarios by itself, a failing scenario fails it, and the order against the
`LoadGenerator` timing test is decided: the stack starts after the tests of mission-control and is stopped again.

Differences from the approved documents:

- The proposal lists `specs/README.md` in its scope. It was not changed: the sibling repositories have the same file and a
  test compares them. What it would have said is in `delivery/spec-driven-development.md`.
- `tools/docs-check` was changed, because its README rule expects a folder for every module.
- Decisions D9 to D16 came during implementation and review. None changes an acceptance criterion.

Left out on purpose: the scenarios in CI, and protection from other worktrees' tests (D14). Not run on Windows.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract changes |
| P-02 | Specification before code, generated models only | N/A | No API or message changes |
| P-03 | Never edit generated code | PASS | No generated file in the diff |
| P-04 | Contracts evolve compatibly | N/A | No contract changes |
| P-05 | Every state change is recorded in the event log | N/A | No OMS code changes |
| P-06 | Kafka only through the transactional outbox | N/A | No OMS code changes |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | Runs are kept apart by `lock`, `heavy` and the port lock; restoring is repeatable. Limit: F-17 |
| P-09 | Commands and queries stay separate | N/A | No OMS code changes |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No OMS code changes |
| P-11 | Layering and conventions | PASS | Sits with the suite's support files and reuses `checkStack` |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | PASS | No API. Every failure is printed with its cause and ends non-zero |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Written before the code they cover; the few that passed at once guard behaviour that already held. See the table above |
| P-15 | Observability | PASS | Each step prints its name and duration into the evidence log |
| P-16 | Security | PASS | No secret in the diff; client secrets are passed on and never printed |
| P-17 | Simplicity and dependencies | PASS | No new dependency, no engine change |
| P-18 | Modules build standalone | PASS | Gradle builds unchanged |
| P-19 | Documentation follows behaviour | PASS | Six pages updated; okf-check and docs-check 0 errors |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 16 |
| security-review | n/a: not required, no security-relevant path is changed | 0 |
| acceptance-review | yes | 4 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A load run that starts during the build is disrupted | fixed | The stack is looked at again after the build (D10) |
| F-2 | code-review | A run in a worktree recreates containers with the worktree's settings | fixed | Settings come from the main checkout (D12); hashes compared with real Compose, equal for all 21 services |
| F-3 | code-review | A jar of an earlier version gets into the image | fixed | Old jars are deleted before the build (D11) |
| F-4 | code-review | A service started with other settings is recreated with the defaults | fixed | The command refuses before it starts (D13) |
| F-5 | code-review | A closed terminal leaves the containers running | fixed | SIGHUP is handled; the restore does not depend on the terminal |
| F-6 | code-review | A change to the root Gradle build reuses the result | fixed | Root build files are `inputs`; asserted in the AC-7 test |
| F-7 | code-review | The stack can run beside oms-core's integration tests of another worktree | rejected | Outside AC-6, which promises rest within one checkout; documented in `testing.md` and D14, and a follow-up |
| F-8 | code-review | Topic and host settings of the shell reach the scenarios | fixed | Every `MC_*` variable except the port is removed (D16) |
| F-9 | code-review | On Windows a path with a space breaks the docker call | fixed | docker runs without a shell. Not run on Windows |
| F-10 | code-review | The queue frees the stack while the restore is running | fixed | The command holds a lock of its own (D15) |
| F-11 | code-review | Simulator settings exported in the shell reach the scenarios | fixed | `SIMULATOR_*` and the JVM options are removed (D16) |
| F-12 | code-review | Two waiting runs can take over the lock file of a dead run together | fixed | The lock is a local port instead of a file (D15) |
| F-13 | code-review | The lock file of a dead run can block for ever after its process id is reused | fixed | As above |
| F-14 | code-review | An empty lock file blocks every later run | fixed | As above |
| F-15 | code-review | Client secrets set in the root `.env` do not reach the scenarios | fixed | They are taken from Compose and passed on (D16) |
| F-16 | code-review | Reading `.env` with Node gives other values than Compose | fixed | Node no longer reads it; see F-15 |
| F-17 | acceptance-review | After SIGTERM or a closed terminal, other tests of the checkout can start while the services still stop | rejected | Real, but at worst one false failure after an aborted run, and closing it needs an engine change (D2). Stated in D15 and `testing.md`, the wording on Ctrl-C corrected, and a follow-up |
| F-18 | acceptance-review | No test shows that the suite's output reaches the log | fixed | "a failing scenario is the exit code" asserts it |
| F-19 | acceptance-review | The lock port is not documented, and the wait for it has no limit | fixed | `testing.md` says how to find the program that holds it |
| F-20 | acceptance-review | `VERIFY_ONLY` stands between imports | fixed | Moved below them |

## Automated Evidence

`evidence/last-run.json`, result `pass`, second run of 2027-01-01. Policy check: PASS.

| Module | Commands | Result |
|---|---|---|
| mission-control | typecheck 17 s; `npm test` 75 s (193 + 11 tests) | pass, reused from the first run |
| stack | `npm run verify:stack` 187 s (build 17 s, start 127 s, scenarios 15 s, restore 24 s) | pass, reused from the first run |
| spec-tooling | `node --test` 213 s (310 tests, none skipped); hook check; ci-status tests | pass |
| oms-knowledge-base | okf-check, check-kb-refs, docs-check and the tests of both tools | pass |

The first run failed in spec-tooling with 3 tests: the pinned list of heavy modules lacked `stack`, and `specs/README.md`
differed from the copies in the two sibling repositories. Both were put right; the code of `stack` and mission-control
did not change afterwards.

## Follow-ups

- An engine setting for a resource that several modules share on one machine, so that the stack and oms-core's integration
  tests of another worktree take turns (D14), and a queue that waits for a command that outlives its shell (F-17).
- The simulator control API and fault injection, the next parts of the Software Factory's stage 1.

## Verdict

Verdict: GOAL MET
