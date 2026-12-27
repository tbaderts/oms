# Tasks — SPEC-0115: Update deprecated CI actions and vitest config

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Capture the mission-control baselines before any edit (AC-6, AC-7)
  - files: specs/changes/SPEC-0115-update-deprecated-ci-actions-and-vitest/evidence/vitest-list-before.json, specs/changes/SPEC-0115-update-deprecated-ci-actions-and-vitest/evidence/npm-test-before.txt
  - verify: in `mission-control`, `npx vitest list --json=<ticket>/evidence/vitest-list-before.json` writes 13 test files, and `npm run typecheck && npm test > <ticket>/evidence/npm-test-before.txt 2>&1` exits 0 with the `environmentMatchGlobs` DEPRECATED line present in the file

- [x] **T-2** Write the failing pin tests in ci-workflow.test.mjs: `REQUIRED_PINS`, `PINNED_WORKFLOWS`, `pinViolations(file, wf)`, `workflow(file = 'build.yml')`, tests "build and spec-gates pin the current action majors (SPEC-0115 AC-1)" and "an old action pin is reported (SPEC-0115 AC-1)" (AC-1, AC-5)
  - files: specs/tools/ci-workflow.test.mjs
  - verify: `cd specs/tools && node --test ci-workflow.test.mjs` fails only the "pin the current action majors" test, listing the `@v4` pins of both workflows; "an old action pin is reported" and all SPEC-0096 tests pass

- [x] **T-3** Bump the action pins in build.yml and spec-gates.yml: checkout@v7, setup-java@v6, setup-node@v7, upload-artifact@v7, gradle/actions/setup-gradle@v5; no other change (AC-1, AC-2, AC-3, AC-4, AC-5)
  - files: .github/workflows/build.yml, .github/workflows/spec-gates.yml
  - verify: `cd specs/tools && node --test` passes (all tests, including both SPEC-0115 tests), and `git diff --stat -- .github/workflows` shows only `uses:` lines changed

- [x] **T-4** Move mission-control's vitest config to `test.projects` (`ui`: jsdom, `test/ui/**`; `node`: node, everything else) with `extends: true`, per design.md (AC-6, AC-7)
  - files: mission-control/vitest.config.ts
  - verify: in `mission-control`, `npx vitest list --json=<ticket>/evidence/vitest-list-after.json` gives the same file set as `vitest-list-before.json`, `test/ui/**` files with `projectName` `ui` and all others `node` (node snippet comparing the two files exits 0); `npm run typecheck && npm test > <ticket>/evidence/npm-test-after.txt 2>&1` exits 0 with the same passed-test counts per vitest run as the baseline and no `DEPRECATED` or `environmentMatchGlobs` in the file

- [x] **T-5** Add one sentence on mission-control's two Vitest projects to the build workflow section of delivery/ci-cd.md (P-19)
  - files: oms-knowledge-base/delivery/ci-cd.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors, and `cd specs/tools && node --test` still passes (it reads ci-cd.md)

- [x] **T-6** After the orchestrator has pushed the change to `main`: read the push run of `build` and its annotations through the GitHub REST API with curl (AC-2, AC-3)
  - files: specs/changes/SPEC-0115-update-deprecated-ci-actions-and-vitest/evidence/ci-push-run.json, specs/changes/SPEC-0115-update-deprecated-ci-actions-and-vitest/evidence/ci-push-annotations.txt
  - verify: `GET /repos/{owner}/{repo}/actions/runs?head_sha=<sha>&event=push` gives a `build` run with `conclusion: success`; its `/jobs` list the 11 module jobs as `success` and `oms-core integration tests` as `skipped`; `GET /repos/{owner}/{repo}/check-runs/{job_id}/annotations` for each job has no message matching `/node\.?js 20|node20|deprecated/i`

- [x] **T-7** After the orchestrator has started a manual `build` run (workflow_dispatch) on the pushed commit: read it and its annotations (AC-4)
  - files: specs/changes/SPEC-0115-update-deprecated-ci-actions-and-vitest/evidence/ci-dispatch-run.json, specs/changes/SPEC-0115-update-deprecated-ci-actions-and-vitest/evidence/ci-dispatch-annotations.txt
  - verify: `GET /repos/{owner}/{repo}/actions/runs?head_sha=<sha>&event=workflow_dispatch` gives a `build` run whose job `oms-core integration tests` is `success` with no annotation matching `/node\.?js 20|node20|deprecated/i`

- [x] **T-8** Settle AC-5's evidence: a `spec-gates` pull request run if one exists, otherwise the static pin check on spec-gates.yml (AC-5)
  - files: specs/changes/SPEC-0115-update-deprecated-ci-actions-and-vitest/evidence/ci-spec-gates.txt
  - verify: either a `spec-gates` run for the commit (`GET …/actions/runs?head_sha=<sha>&event=pull_request`) succeeded with no matching annotation, or the API shows none and `cd specs/tools && node --test` passes with `spec-gates.yml` in `PINNED_WORKFLOWS`; the file records which

- [x] **T-9** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0115` exits 0

## Notes

- T-1 must run before T-4 touches `vitest.config.ts`: the baselines are what AC-6 and AC-7 compare
  against.
- T-6 to T-8 need a pushed commit. Agents never commit or push: after T-5 the implementer stops
  and asks the orchestrator to commit, push to `main` and start a manual `build` run. `gh` is not
  installed; the API is read with curl (a `GITHUB_TOKEN` from the environment only if needed, never
  written to evidence).
- T-9 is run by the orchestrator in its own session.
- **Implementation stopped after T-5 (2026-12-09), waiting for the push.** Local state: T-1 to T-5
  ticked; `node --test` in specs/tools 31/31; mission-control `npm run typecheck && npm test` exit 0,
  12 files / 41 tests + 1 file / 3 tests (same as baseline), no vitest deprecation warning
  (evidence/npm-test-after.txt). After the orchestrator commits, pushes to `main` and starts a
  manual `build` run on that commit:
  - T-6: for the pushed SHA, `curl -s https://api.github.com/repos/tbaderts/oms/actions/runs?head_sha=<sha>&event=push`
    → the `build` run is `completed`/`success`; `…/actions/runs/<run_id>/jobs` → the 11 module jobs
    `success`, `oms-core integration tests` `skipped`; `…/check-runs/<job_id>/annotations` for each
    job → no message matching `/node\.?js 20|node20|deprecated/i`. Save to evidence/ci-push-run.json
    and evidence/ci-push-annotations.txt.
  - T-7: same with `event=workflow_dispatch` → job `oms-core integration tests` `success`, no
    matching annotation. Save to evidence/ci-dispatch-run.json and evidence/ci-dispatch-annotations.txt.
  - T-8: `event=pull_request` for spec-gates; with no pull request (expected), record in
    evidence/ci-spec-gates.txt that AC-5 rests on the AC-1 static pin check of spec-gates.yml.
- T-6 result (2026-12-09): push run 48281606768 of `build` on c59d691 completed `success`. 11 module jobs `success`, `oms-core integration tests` `skipped`; 0 annotations on all 12 jobs (`GET /repos/tbaderts/oms/check-runs/<job>/annotations`).
- T-8 result (2026-12-09): the repository has no `pull_request` runs (`total_count` 0), so `spec-gates` has never run on GitHub; AC-5 rests on the static pin check of spec-gates.yml in `specs/tools/ci-workflow.test.mjs`.
- T-7 result (2026-12-09): manual (`workflow_dispatch`) run 48292898893 of `build` on c59d691 completed `success`; `oms-core integration tests` `success`, all 12 jobs `success`, 0 annotations on every job.
