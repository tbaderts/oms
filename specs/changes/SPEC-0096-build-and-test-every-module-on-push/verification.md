# Verification — SPEC-0096: Build and test every module on push

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

`ci-workflow.test.mjs` is `specs/tools/ci-workflow.test.mjs`; it runs in spec-tooling's
`node --test` (evidence/spec-tooling-1.log, 22/22 pass). The real runs are read with
`check-runs.mjs` (output in `check-runs.out.txt`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Triggers; integration job only nightly, manual or labelled PR | `ci-workflow.test.mjs#triggers on push to main, nightly, manually and on labelled pull requests` and `#integration job runs only nightly, manually or with the run-integration label` (now an exact match of the `if` expression, after review finding 4). Real: push run 47483037661 skipped the integration job; dispatch run 47483951042 ran it | PASS |
| AC-2 | Every module in config.json has a job; a missing one fails | `ci-workflow.test.mjs#every module in specs/config.json has a job` and `#a module missing from the workflow is reported` (adds `extra-module`, expects exactly it missing) | PASS |
| AC-3 | One failing module does not stop the others; run is `failure` | `ci-workflow.test.mjs#modules fail independently` (`fail-fast: false` on every matrix, no `needs`). Real: push run 47374322440 (a84ba9f) concluded `failure` with 2 failed jobs, and all 9 other jobs ran to completion with `success`; 47371159120 (c9e648b) had 5 failed and 5 successful module jobs. Recorded in `red-runs.txt`: both runs were later deleted from GitHub (404) | PASS |
| AC-4 | Push run green, one successful job per module | `check-runs.mjs --push 67d653b…` → PASS: run 47483037661 `success`, 10/10 module jobs `success` | PASS |
| AC-5 | Push run skips integration; oms-core unit step succeeds | Same run: `oms-core integration tests` `skipped`; oms-core step `Build and test` (`assemble test`) `success`; no step runs `integrationTest` | PASS |
| AC-6 | Manual run green including integration step | `check-runs.mjs --dispatch` → PASS: run 47483951042 (67d653b) `success`; step `Integration tests (oms-core integrationTest)` `success` (9:57) | PASS |
| AC-7 | `oms-price-service/gradlew` is 100755 | `ci-workflow.test.mjs#every gradlew is executable in git` passes; `git ls-files -s` shows 100755 for all 7 `gradlew`; the oms-price-service job is green on GitHub | PASS |
| AC-8 | okf-check 0 errors; ci-cd.md lists the workflow; TD-13 resolved | `node tools/okf-check/okf-check.mjs oms-knowledge-base`: 0 errors, 213 warnings (2026-12-05). `ci-workflow.test.mjs#ci-cd page lists the build workflow and TD-13 is gone` passes; the TD-13 row is deleted, as the register's convention for resolved items says | PASS |

## Goal Assessment

Goal: "Build and unit-test every module on push to main, with the integration tests nightly or on a
label, so a broken module is found without someone running its checks by hand. Closes TD-13."

Met, in spirit as well as by the letter. Every module in `specs/config.json` now builds and tests
on every push in its own job (about 3 minutes). oms-core's integration tests run nightly, on a
manual run, or on a labelled pull request (about 10 minutes). Both kinds of run are green on
`67d653b`. The workflow also showed its value on its very first run: it found that
mission-control's tests had been broken on every platform since SPEC-0094, and that three modules
did not build on Linux. Nobody had noticed either. All of them are fixed (T-8).

Gaps, named honestly:
- **Lint is relaxed for oms-ui's React build in CI** (`CI=false`), as it already is for local and
  Docker builds. The 8 `react-hooks/exhaustive-deps` warnings are a follow-up.
- **Repository tooling tests outside `specs/config.json` still don't run on push**: okf-check's own
  `npm test`, `check-kb-refs.mjs`, and `tools/spec-hooks/check-hooks.test.mjs`. The first two are
  TD-14, which stays open. The goal names modules, so this is outside scope.
- **CI reports but does not gate.** There is no branch protection, as the proposal scoped it.
  ci-cd.md says so.

## Policy Review

Checked against the diff `917e463..67d653b` (SPEC-0096 files only) plus the uncommitted test
hardening from review findings 3, 4 and 6.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | No contract touched. The oms-contracts job runs `check`, including the contract-folder guard, on every push |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | N/A | Nothing under `build/generated*` |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | N/A | No order state change |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka code |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No order updates; runs have no side effects (`contents: read`) |
| P-09 | Commands and queries stay separate | N/A | No API change |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No state transition |
| P-11 | Layering and conventions | PASS | Workflow sits beside `spec-gates.yml` with the same actions and Node version; tests follow `spec.test.mjs` (`node:test`, `assert/strict`) |
| P-12 | Jackson 3 only | N/A | No Java code |
| P-13 | Errors and validation follow the framework specs | N/A | No API errors |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | `ci-workflow.test.mjs` was seen failing before `build.yml` existed (T-1); AC-4 to AC-6 are proven by `check-runs.mjs` against real runs. The mission-control fix is test code, proven by its suite going green |
| P-15 | Observability | PASS | One job per module names the broken module; failed Gradle jobs upload test reports |
| P-16 | Security | PASS | `permissions: contents: read`, no secrets, no `pull_request_target`; the run check needs no token |
| P-17 | Simplicity and dependencies | PASS | No new library (`js-yaml` from okf-check). Tracking `oms-ui/frontend/package-lock.json` adds no dependency; it pins what was already installed |
| P-18 | Modules build standalone | PASS | Each Gradle job builds one module with its own `gradlew` from its directory, now on every push |
| P-19 | Documentation follows behaviour | PASS | ci-cd.md describes the workflow; the TD-13 row is deleted |

## Independent Review

spec-reviewer verdict: **MET**. Findings and resolutions:

1. **[major] The red-run evidence for AC-3 is gone** (runs 47371159120 and 47374322440 return 404).
   *Resolved:* I confirmed the 404s. The job lists and the `failure` conclusion of 47374322440 were
   read through the API during T-7 and are recorded in `red-runs.txt`. That covers AC-3's real-run
   part, alongside the static test.
2. **[minor] verification.md not filled in.** *Resolved:* this document.
3. **[minor] The `spec.test.mjs` dirty-path list was wider than the engine's `engineFiles()`.**
   *Fixed:* it now uses `specs/templates/*.md` and `.claude/skills/spec-*/SKILL.md`, the same files
   the engine stamps.
4. **[minor] The AC-1 integration-condition test only checked substrings.** *Fixed:* it now
   compares the whitespace-normalised `if` with the exact expected expression.
5. **[minor] `CI=false` for oms-ui is recorded only in the YAML and design.md.** *Resolved:* listed
   under Follow-ups below.
6. **[minor] The `stubRegistry` retry loop swallowed errors.** *Fixed:* if the target cannot be
   built, the error now names the records that could not be registered.
7. **[minor] Commits c9e648b ("archiving done tickets") and a84ba9f ("config changes") don't
   follow Conventional Commits, don't name the ticket, and mix tickets.** *Accepted:* they are
   already pushed to `main`, and force-pushing is not allowed. 67d653b follows the convention.

The fixes for 3, 4 and 6 are test-only, and were made after the green GitHub runs. They are
uncommitted and covered by the local `spec verify` below. They will next run on GitHub with the
next push.

## Automated Evidence

`evidence/last-run.json`, ran 2026-12-05T05:44Z, result **pass**. Policy check pass. Modules:
spec-tooling, oms-knowledge-base, oms-price-service, oms-ui, mission-control.

| Module | Command | Exit |
|---|---|---|
| spec-tooling | `node --test` (22/22) | 0 |
| oms-knowledge-base | none configured (`verify: []`); okf-check run by hand: 0 errors | — |
| oms-price-service | `gradlew.bat check` | 0 |
| oms-ui | `npm test -- --watchAll=false --passWithNoTests` (389 tests) | 0 |
| oms-ui | `gradlew.bat check` | 0 |
| mission-control | `npm run typecheck` | 0 |
| mission-control | `npm test` (37 + 3 tests) | 0 |

The first verify run of the day (05:40Z) failed in mission-control's UI tests with "document is
not defined". It ran while the reviewer agent was also running tests in the same tree, and it did
not reproduce: rerunning `npm test` gave 40/40, and so did this verify. It is noted here in case it
turns out to be flaky.

Real runs on GitHub (`check-runs.out.txt`): push 47483037661, 3:00 in total, longest job
oms-exchange-simulator at 2:57. Manual 47483951042, 10:01 in total, integration job 9:57.

## Follow-ups

- Fix the 8 `react-hooks/exhaustive-deps` warnings in `Blotter.tsx` and `StreamingBlotter.tsx`, then
  remove `CI=false` from `build.yml`. SPEC-0110 (oms-ui to Vite) is the natural home for this.
- Bump the actions GitHub flags as deprecated: `actions/setup-java@v5`, and the Node 24 versions of
  checkout, setup-node, upload-artifact and setup-gradle.
- Run okf-check's own tests, `check-kb-refs.mjs` and `tools/spec-hooks/check-hooks.test.mjs` in
  the workflow (TD-14).
- mission-control's vitest config uses the deprecated `environmentMatchGlobs`; move it to
  `test.projects`.
- Commit-tool hazard: with `core.filemode=false`, the commit tool used for c9e648b and a84ba9f
  dropped a staged mode change twice. Commit mode changes with a plain `git commit` from a
  terminal.

## Verdict

Verdict: GOAL MET
