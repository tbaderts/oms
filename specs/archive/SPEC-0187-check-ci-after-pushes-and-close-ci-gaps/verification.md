# Verification — SPEC-0187: Check CI after pushes and close CI gaps

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The logs are in `evidence/`. CI = `spec-tooling-3.log` (`ci-status.test.mjs`), HOOK = `spec-tooling-2.log`
(`check-hooks.test.mjs`), WF = `spec-tooling-1.log` (`ci-workflow.test.mjs`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Waits for every run, one line per run, exit 0 | CI: "push waits for every run and exits 0", "push as a process". Also run for real on commits 6808d158 and a9b3babb: exit 0 | PASS |
| AC-2 | A failed run gives exit 1 with workflow, jobs, steps, URL and log command | CI: "push names the failed jobs and steps", "push as a process". The acceptance reviewer also ran it for real on two commits with failed CI: exit 1 | PASS |
| AC-3 | An unknown result gives exit 2 with the reason, never success | CI: "push exits 2 when the result is unknown", "the script also runs through a symlinked folder", "push as a process" | PASS |
| AC-4 | A failed nightly is in the session's context, a passed one adds nothing | CI: "nightly hook reports a failure and is silent on success"; HOOK: "session start reports the nightly", which runs the registered command through bash | PASS |
| AC-5 | Without an answer from `gh` the hook exits 0 within 10 s with one line | CI: "nightly hook never fails a session" (missing, signed out, hanging); HOOK: "session start reports the nightly" | PASS |
| AC-6 | A push runs the lint, the `okf-check` tests and `check-kb-refs`, and a failure fails the job | WF: "the added checks run on every push" | PASS |
| AC-7 | A `verify` command missing in `build.yml` fails the tests, by module and command | WF: "every verify command runs in CI", "a verify command missing from CI is reported" | PASS |
| AC-8 | CLAUDE.md names the command, the wait, and what to do on exit 1 and 2 | CI: "CLAUDE.md tells how to check a push" | PASS |
| AC-9 | The CI/CD page describes it, the gaps are gone, the checks pass | CI: "the CI page describes the check and no longer lists the closed gaps"; `okf-check` 0 errors, `check-kb-refs` 0 findings, docs-check 0 errors (`oms-knowledge-base-1.log`, `-3.log`, `-4.log`) | PASS |

## Goal Assessment

The goal has three parts, and each is there:

- **After each push, watch CI and fix failures before the next ticket.** The command waits and reports, and
  CLAUDE.md says when to run it and what to do with each exit code. It is an instruction, not a hook that
  enforces it; the approved proposal chose this.
- **At session start, check the last nightly.** The hook does this. A failed nightly of 23 to 25 December
  would have been reported in the next session.
- **`build.yml` runs what only `spec verify` ran.** The three missing checks are in, and the guard keeps
  the two lists together.

Not observed at the time of this verdict:

- A real Claude Code session start with the new hook. The test runs the registered command as Claude Code
  does, but not Claude Code itself.
- The changed `build.yml` on GitHub, and the command on a commit that was just pushed. Both happen with this
  ticket's own push, after the gate.

Left out on purpose: the sibling repositories, blocking checks, and the `OpenWiki Update` workflow.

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
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema |
| P-08 | Concurrency and idempotency are explicit | N/A | The command only reads |
| P-09 | Commands and queries stay separate | N/A | No oms-core code |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state |
| P-11 | Layering and conventions | N/A | No Java code |
| P-12 | Jackson 3 only | N/A | No Java code |
| P-13 | Errors and validation follow the framework specs | N/A | No API |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a test; the confirmed code findings F-1, F-2 and F-6 were fixed test-first |
| P-15 | Observability | N/A | No service code |
| P-16 | Security | PASS | `gh` holds the sign-in; arguments go to `gh` and `git` as a list; control characters from GitHub are removed |
| P-17 | Simplicity and dependencies | PASS | One file, Node built-ins only |
| P-18 | Modules build standalone | PASS | No Gradle build changes; the three modules were verified |
| P-19 | Documentation follows behaviour | PASS | `ci-cd.md`, `testing.md`, `oms-ui.md`, `log.md`, CLAUDE.md and the oms-ui README are updated |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 4 |
| security-review | n/a — `spec step` printed "not required: no security-relevant path is changed" | 0 |
| acceptance-review | yes | 3 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | `push` ended as "CI passed" without any run when the time limit was below the start limit | fixed | Test first in "push exits 2 when the result is unknown"; the shorter of the two limits now ends the wait with exit 2 |
| F-2 | code-review | Started through a symlinked folder, the script did nothing and exited 0 | fixed | Test first: "the script also runs through a symlinked folder"; the real path is compared |
| F-3 | code-review | `spec.test.mjs` pins the lists of spec-tooling in `specs/config.json` and failed | fixed | The two new entries were added, with the maintainer's permission for this guarded file |
| F-4 | code-review | The edit of `specs/README.md` broke the rule that the siblings hold the same text | fixed | Edit taken back; the oms-only hook is described in `delivery/ci-cd.md` |
| F-5 | acceptance-review | `architecture/context/oms-ui.md` still said that the lint is not part of CI (P-19) | fixed | Page corrected and added to the design's list |
| F-6 | acceptance-review | The guard accepted Gradle commands with `\|\| true` or `-x test` | fixed | Three cases added first to "a verify command missing from CI is reported"; only task names and `--no-daemon` are understood now |
| F-7 | acceptance-review | The same outdated statement in `oms-ui/README.md` and the comment in `eslint.config.mjs` | fixed | Both corrected; oms-ui added to the ticket's modules |

## Automated Evidence

`spec verify SPEC-0187`, 2026-12-30 17:15 UTC: **pass**, 11 commands, all with exit code 0
(`evidence/last-run.json`). Policy check: 0 errors, 0 warnings. An earlier full run passed at 12:37 UTC. SPEC-0188
was committed after it and changed inputs of two modules, so those two ran again. oms-ui had not changed
since, and its result was reused.

| Module | Commands | Result |
|---|---|---|
| spec-tooling | `node --test`; `check-hooks.test.mjs`; `ci-status.test.mjs` | 299, 10 and 11 tests pass, none skipped |
| oms-knowledge-base | `okf-check` and its tests; `check-kb-refs`; docs-check and its tests | 0 errors (38 warnings), 87 tests; 0 findings; 0 errors, 41 tests |
| oms-ui (12:33 UTC, reused) | `npm test`; `npm run lint`; `./gradlew check` | 621 tests pass; 0 errors (8 warnings); build successful |

## Follow-ups

None filed as tickets yet.

- **`OpenWiki Update` fails every day** (29 and 30 December): the repository has no `OPENROUTER_API_KEY` secret, and
  GitHub Actions may not create pull requests there. The maintainer decides whether to set it up or disable it.
- The same check after a push for developer-cockpit and knowledge-server, one ticket each.

## Verdict

Verdict: GOAL MET
