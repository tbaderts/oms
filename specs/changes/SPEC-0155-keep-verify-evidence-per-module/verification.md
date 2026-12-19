# Verification — SPEC-0155: Keep verify evidence per module

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `specs/tools/spec.test.mjs`. They passed in the latest `spec verify --all` run
(evidence/spec-tooling-1.log, 97/97).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Only the changed module runs; the other is reused with its earlier time; fresh | "only the changed module runs again (SPEC-0155 AC-1)", "a module is reused only with its command entries (SPEC-0155 AC-1)" (evidence/spec-tooling-1.log). Also seen live: the second verify of this ticket reused both modules and took 0.8s instead of about 3 minutes | PASS |
| AC-2 | A changed producer re-runs its consumer; a changed consumer runs alone | "a changed module re-runs its consumers (SPEC-0155 AC-2)" (evidence/spec-tooling-1.log) | PASS |
| AC-3 | Changed commands or a failed result re-run the module | "changed commands or a failed result re-run a module (SPEC-0155 AC-3)", "a module whose run throws fails, with its commands recorded (SPEC-0155 AC-3)" (evidence/spec-tooling-1.log) | PASS |
| AC-4 | `--all` runs every module, none reused | "--all runs every module (SPEC-0155 AC-4)" (evidence/spec-tooling-1.log); this ticket's final run was `--all`, and none of its commands is reused | PASS |
| AC-5 | Stale modules named in `status --json`, `status` and the gate; fresh after a re-run | "stale modules are named (SPEC-0155 AC-5)", "a module edited after its own commands ended is stale (SPEC-0155 AC-5)" (evidence/spec-tooling-1.log) | PASS |
| AC-6 | Independent modules overlap; a shared lock, a producer/consumer pair or a limit of 1 does not | "independent modules run at the same time, locked or related ones do not (SPEC-0155 AC-6)", "a consumer listed first still waits for the module it consumes (SPEC-0155 AC-6)" (evidence/spec-tooling-1.log). Also seen live: this ticket's knowledge-base commands ran during the 188s engine suite | PASS |
| AC-7 | Status shows every running command; none once the run ends | "status shows every running command (SPEC-0155 AC-7)" (evidence/spec-tooling-1.log) | PASS |
| AC-8 | Legacy evidence judged as before; the gate accepts it when fresh; the next run runs every module | "evidence from before the change still counts (SPEC-0155 AC-8)", with the legacy file written by the engine at commit deb2027 (evidence/spec-tooling-1.log) | PASS |
| AC-9 | Full suite passes, no sibling drift, docs updated | "README, skill and knowledge base describe module reuse (SPEC-0155 AC-9)", "developer-cockpit has the per-module engine (SPEC-0155 AC-9)", "knowledge-server has the per-module engine (SPEC-0155 AC-9)" (evidence/spec-tooling-1.log); `install --check` exit 0 for both siblings | PASS |

## Goal Assessment

The goal: keep the evidence fingerprint per module, so that `spec verify` re-runs only the modules
that changed and their consumers, and run independent modules concurrently.

- **Met.** `last-run.json` now holds a record per module.
  - A re-run reuses every module whose files and commands are unchanged and whose last result
    passed. It re-runs a module that changed, and every module that consumes it.
  - Independent modules run side by side, within `verify.concurrency`.
- **On this ticket itself.** The re-run with nothing changed took 0.8s instead of about 3 minutes.
  The first run overlapped the knowledge-base checks with the engine suite.
- **What it means for oms.** All the Gradle modules share `"lock": "gradle"`, so the saving there
  comes mostly from reuse: a documentation or review fix no longer re-runs oms-core's 7.7-minute
  suite. Overlap applies to the Node modules alongside one Gradle build.
- **A deliberate limit.** A module's files are its own folders. A change elsewhere that its
  commands read, such as `specs/config.json` for spec-tooling, does not re-run it. The README says
  so and points to `--all`.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No API or schema contract touched |
| P-02 | Specification before code, generated models only | N/A | No generated models; file and JSON shapes specified in design.md |
| P-03 | Never edit generated code | N/A | No generated code |
| P-04 | Contracts evolve compatibly | PASS | `status --json` `evidence` keeps result, ranAt, modules, fresh and coversModules, and adds staleModules and moduleRuns. Legacy `last-run.json` is still read (AC-8). `fresh` now also turns false when a module's configured commands change, and top-level `ranAt` is the latest verification even when all modules were reused; the reviewer accepted both |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database |
| P-08 | Concurrency and idempotency are explicit | PASS | The limit and locks are explicit in config. Producers end before consumers start in any ticket order (round-1 fix, tested), and a cycle falls back to one at a time without hanging. Reuse is decided by content hash and command list |
| P-09 | Commands and queries stay separate | N/A | No CQRS code |
| P-10 | State transitions go through the state machine and task pipeline | N/A | Ticket stages unchanged |
| P-11 | Layering and conventions | PASS | Small helpers (`modulesToRun`, `evidenceFreshness`, `producersIn`, `verifyConcurrency`) next to `fingerprint` and `cmdVerify` |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | CLI errors through `fail()` and gate errors; an engine error in a module fails that module (tested) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a named test written before the code; the review findings got failing tests first |
| P-15 | Observability | N/A | No service; the run output and progress name reused and running modules |
| P-16 | Security | PASS | Commands still come only from `specs/config.json`; no new input reaches a shell; evidence stays agent-read-only |
| P-17 | Simplicity and dependencies | PASS | No dependency; `child_process.spawn` |
| P-18 | Modules build standalone | PASS | Siblings carry the same engine (`install --check` exit 0); the new config keys are optional |
| P-19 | Documentation follows behaviour | PASS | README "Re-running a verification", spec-verify skill, KB delivery page, all matching the code (reviewer, round 2) |

## Independent Review

The spec-reviewer agent reviewed the ticket in two rounds.

**Round 1: NOT MET.** The ticket was reopened at implement, and tasks T-11 to T-13 were added.

- *Blocking: a consumer listed first in the ticket started before its producer and overlapped it.*
  - Cause: the start-anyway fallback, meant for cycles, also fired for ordinary waits.
  - Fixed: the scheduler first starts any ready module. The fallback applies only when nothing
    runs and nothing is ready.
  - Test: the consumer-listed-first AC-6 case.
- *Blocking: an exception inside a module's run was swallowed, and the module was recorded as a
  pass.*
  - Fixed: the module now fails, and its commands that did not end are recorded with
    `exitCode: null`.
  - Test: the throwing-module AC-3 case.
- *Minor: the README overstated what a re-run covers, and how modules wait for their producers.*
  - Fixed.
- *Minor: a module's fingerprint was taken at the end of the whole run.*
  - Fixed: it is now taken when the module's own commands end.
  - Test: the AC-5 case for an edit made after the module ended.
- *Minor: a module could be reused without matching command entries.*
  - Fixed: reuse now requires them to match.
  - Test: the AC-1 case for command entries.

**Round 2: MET.** The reviewer reproduced both blocking cases against the final engine and found
them fixed. It confirmed that a cycle in `impacts` completes without hanging. It left two minor
notes, which are recorded under Follow-ups.

## Automated Evidence

`evidence/last-run.json`:
- ran 2026-12-19T14:49:12Z with `--all`, result **pass**;
- policy check passed with no errors, on the changes since main (merge-base deb2027f);
- modules oms-knowledge-base and spec-tooling, each with its own fingerprint in `moduleRuns`.

| Module | Command | Exit | Seconds | Reused |
|---|---|---|---|---|
| spec-tooling | `node --test` (97/97) | 0 | 188 | no |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 | no |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 29 | no |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 1 | no |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 1 | no |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 7 | no |

Also run:
- `node --test tools/spec-hooks/check-hooks.test.mjs`: 7/7.
- `spec install ../developer-cockpit --check` and `../knowledge-server --check`: exit 0.

## Follow-ups

- **A file descriptor can stay open.** If writing a log header throws after the log was opened, the
  file descriptor is not closed until the process exits. The effect is negligible; a try/finally
  would close it.
- **Build outputs could make a producer stale.** A consumer whose build writes untracked,
  non-ignored files into a producer's folder would make that producer stale right after the run,
  because each fingerprint is now taken when its module ends. This has not been seen in oms, where
  Gradle outputs are ignored.
- **Files outside a module's folders.** A module's fingerprint does not cover files outside its
  folders that its commands read, such as `specs/config.json` for spec-tooling. Today `--all` is
  the answer. A per-module `inputs` list in config could close this gap.
- **Cockpit.** The developer cockpit could show per-module evidence and stale modules from
  `status --json` `evidence.moduleRuns` and `evidence.staleModules`, and label `ranAt` as "latest
  verification".

## Verdict

Verdict: GOAL MET
