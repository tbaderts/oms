# Verification — SPEC-0158: Queue verify runs that share a module

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The tests are in `specs/tools/queue.test.mjs` and passed in the latest `spec verify` (evidence/spec-tooling-1.log).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A second run of a module in one checkout waits; own evidence | `a second run of the same module waits in one checkout`; `modules with the same lock wait for each other between runs`; `runs that arrive at the same moment never overlap`; `a running run blocks whatever its number is`; `a run that lost its place starts no further command` | PASS |
| AC-2 | Runs without shared modules run together | `runs with different modules run at the same time`; `a run that reuses all its modules does not queue` | PASS |
| AC-3 | Heavy module exclusive across worktrees | `a heavy module is exclusive across worktrees`; `oms-core is heavy in this repository` | PASS |
| AC-4 | Not heavy: two worktrees at once | `a module that is not heavy runs in two worktrees at once` | PASS |
| AC-5 | Status shows queued, ticket and module | `a queued run shows what it waits behind` | PASS |
| AC-6 | First come, first served | `waiting runs start in the order they arrived`; `a number is taken only when every entry could be read` | PASS |
| AC-7 | A killed run frees its module within 10 s | `a killed run frees its module`; `the build of a killed run gets a moment to stop`; `a living command holds the module however old the beat is` | PASS |
| AC-8 | An interrupted queued run holds nothing | `a killed waiting run does not hold its place` | PASS |
| AC-9 | Opposite module order: both complete | `two runs that need the same two modules in opposite order both complete` | PASS |
| AC-10 | The wait is in no duration | `waiting is not part of a duration` | PASS |
| AC-11 | `--no-wait` exits 4, runs and writes nothing | `--no-wait exits 4 without running`; `--no-wait does not wait for an entry that cannot be read` | PASS |
| AC-12 | The tests pass on Windows and on Linux | Linux: this run. Windows: not run; no Windows machine is available to the agent. Read through by two reviews, and `a queue file that is held open does not end the run` injects the errors Windows gives | PARTIAL |

## Goal Assessment

On Linux the goal is met: `spec verify` can be started at any time, runs that share a module wait their turn, and
oms-core never runs twice on the machine. The acceptance review also ran 32 tickets in two stress runs, with killed
and stopped runs, and found no overlap and no hang.

Open: AC-12 on Windows. Limits, stated in `specs/README.md`: Gradle runs outside `spec verify` and second clones are
not seen, and a build that ignores its interrupt can go on for a few seconds next to the following run. Deviations
from the design are in the notes of `tasks.md`.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No contract or generated model |
| P-03 | Never edit generated code | N/A | No generated code |
| P-04 | Contracts evolve compatibly | N/A | No contract; the JSON only gains fields |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database change |
| P-08 | Concurrency and idempotency are explicit | PASS | The order, the entry's life and every retry are explicit and tested with real processes |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order transition |
| P-11 | Layering and conventions | PASS | The queue is one section of the engine; the setting is in `config.json` |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | PASS | Clear messages and a documented exit code 4 |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests written and seen failing before the code; AC-12 lacks its Windows run |
| P-15 | Observability | N/A | No service; `spec status` shows the queue |
| P-16 | Security | PASS | No secret or endpoint; entries hold ids, paths and times |
| P-17 | Simplicity and dependencies | PASS | No dependency, no service, no lock file |
| P-18 | Modules build standalone | PASS | No module build touched |
| P-19 | Documentation follows behaviour | PASS | README, skill, delivery page and `log.md` updated; documentation checks pass |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes (two rounds) | 16 |
| security-review | n/a — no security-relevant path is changed | 0 |
| acceptance-review | yes (two rounds) | 9 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A run with a higher number that is already running did not block | fixed | A running run blocks whatever its number is; an evicted run takes a new number |
| F-2 | code-review | A stalled engine lost its module while its command went on | fixed | A living command keeps the entry |
| F-3 | code-review | A number was taken although an entry could not be read | fixed | The queue is read again first |
| F-4 | code-review | The second write of a new entry could crash the run on Windows | fixed | Retried for 5 s |
| F-5 | code-review | Two spellings of one checkout path on Windows | fixed | Native real path, lower case on Windows |
| F-6 | code-review | The ticket was not reloaded after the wait | fixed | Reloaded; stops with a message when it is gone |
| F-7 | code-review | A failed delete could spoil the exit code | fixed | Each delete is guarded |
| F-8 | code-review | The Gradle daemon outlives a killed run | fixed | 6 s to stop, chosen from a measurement (notes of `tasks.md`) |
| F-9 | code-review | The limit for a dead run's command ran on during a sleep | fixed | Counted from what the waiting run observes |
| F-10 | code-review | Second round: a stalled run went on after it lost its place | fixed | It starts no further command and fails with a message |
| F-11 | code-review | Second round: a queued run could recreate a moved ticket folder | fixed | Checked before progress is written |
| F-12 | code-review | Second round: `--no-wait` always refused behind an old unreadable entry | fixed | It waits until ages can be judged |
| F-13 | code-review | Second round: a process id reused after a reboot held the module | fixed | Entries from before the machine started do not count |
| F-14 | code-review | Second round: a run could queue behind its own old entry | fixed | Own old entries are removed |
| F-15 | code-review | Second round: no time to stop when the command died later than its run | fixed | Counted from the end of the command |
| F-16 | code-review | Second round: a new command could be missing from the entry for 5 s | fixed | A failed write is repeated after 100 ms |
| F-17 | acceptance-review | The second write of a new entry could crash the run | fixed | Same fix as F-4 |
| F-18 | acceptance-review | The delete in the exit handler was not guarded | fixed | Same fix as F-7 |
| F-19 | acceptance-review | `--no-wait` could block for 2 minutes on an unreadable entry | fixed | Exits 4 after 3 s |
| F-20 | acceptance-review | Planning after the wait used the old ticket and configuration | fixed | Ticket reloaded; the README says the configuration is read once |
| F-21 | acceptance-review | The JSON shape differed from the design without a note | fixed | Noted in `tasks.md` |
| F-22 | acceptance-review | Letter case of the checkout path on Windows | fixed | Same fix as F-5 |
| F-23 | acceptance-review | Second round: a reused process id can keep `--no-wait` at exit 4 | fixed | The README states it and what clears it |
| F-24 | acceptance-review | Second round: no message while waiting for an unreadable entry | rejected | Entries are written whole, so this needs a damaged file, and the wait ends after 2 minutes at most; not worth more code |
| F-25 | acceptance-review | Second round: wrong test duration in the notes | fixed | Corrected |

## Automated Evidence

`evidence/last-run.json`, 2026-12-26T10:44Z: PASS. One policy warning about `docker-compose.yml`, which is not part of this
ticket. `node --test`: 183 pass, 0 fail.

| Module | Command | Exit |
|---|---|---|
| spec-tooling | `node --test` | 0 |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 |

## Follow-ups

- The refreshed engine in developer-cockpit and knowledge-server is not committed there; the maintainer does that.

## Verdict

Verdict: GOAL NOT MET
