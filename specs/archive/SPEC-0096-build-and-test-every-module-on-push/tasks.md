# Tasks — SPEC-0096: Build and test every module on push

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

- [x] **T-1** Write the failing workflow tests in `specs/tools/ci-workflow.test.mjs`. They cover the triggers, the integration job condition, module coverage, the missing-module case, independent failures, `gradlew` modes, and the ci-cd page plus TD-13 (AC-1, AC-2, AC-3, AC-7, AC-8)
  - files: specs/tools/ci-workflow.test.mjs
  - verify: `cd specs/tools && node --test ci-workflow.test.mjs` fails, because `build.yml` is missing, `oms-price-service/gradlew` is 100644, and TD-13 is present. `node --test spec.test.mjs` still passes
- [x] **T-2** Make `oms-price-service/gradlew` executable in git (AC-7)
  - files: oms-price-service/gradlew (mode only)
  - verify: `git ls-files -s oms-price-service/gradlew` shows `100755`, and the gradlew test in `ci-workflow.test.mjs` passes
- [x] **T-3** Add `.github/workflows/build.yml` as in design §1 (AC-1, AC-2, AC-3, AC-5)
  - files: .github/workflows/build.yml
  - verify: in `ci-workflow.test.mjs`, the trigger, integration-condition, coverage, missing-module and fail-independently tests pass
- [x] **T-4** Update `delivery/ci-cd.md`, and delete the TD-13 row from the technical debt register (AC-8)
  - files: oms-knowledge-base/delivery/ci-cd.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md
  - verify: `cd specs/tools && node --test` passes in full, and `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors
- [x] **T-5** Write `check-runs.mjs` in the ticket folder, with `--push <sha>` and `--dispatch` checks against the public GitHub API (AC-4, AC-5, AC-6)
  - files: specs/changes/SPEC-0096-build-and-test-every-module-on-push/check-runs.mjs
  - verify: `node <D>/check-runs.mjs --push 8738b3f` exits 1 with "no build run", and `--dispatch` exits 1 with "no workflow_dispatch run". These are the red runs: no `build` workflow exists on GitHub yet
- [x] **T-6** Run `spec verify` locally (AC-1, AC-2, AC-3, AC-7, AC-8)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0096` exits 0
- [x] **T-8** Fix the failures of the first push run (c9e648b): restage the `gradlew` mode, track `oms-ui/frontend/package-lock.json`, build oms-ui with `CI=false`, and fix mission-control's `stubRegistry` for record references (AC-4, AC-7; design: Alternatives & Decisions, T-8)
  - files: oms-price-service/gradlew (mode), oms-ui/frontend/.gitignore, oms-ui/frontend/package-lock.json, .github/workflows/build.yml, mission-control/test/support/stubRegistry.ts
  - verify: in a clean worktree of c9e648b, `node --test` fails only the gradlew test, and with the staged mode it passes 22/22. In mission-control, `npm run typecheck` and `npx vitest run` pass (40/40). In oms-ui, `CI=true npm test` passes (389), and `CI=false gradlew assemble check` passes. `spec verify` exits 0
- [x] **T-7** Get real runs: block for the maintainer to review, commit and push, then start one manual run of `build`. Read both runs (AC-4, AC-5, AC-6)
  - files: none, unless a run shows a Linux-only build failure (see Notes)
  - verify: `node <D>/check-runs.mjs --push <pushed sha>` and `--dispatch` both exit 0

## Notes

- `<D>` is `specs/changes/SPEC-0096-build-and-test-every-module-on-push`.
- T-7 needs a push, which CLAUDE.md leaves to the maintainer (proposal, resolved question 1). The
  ticket blocks at T-7 with the exact commands, and continues when unblocked.
- If a real run fails on a Linux-only build problem, the fix is added as a task here and recorded in
  design.md, as the design's Risks section says. Then T-7 repeats with a new push.
- Added during T-1: `spec.test.mjs#install copies the engine and starter files once` treated any
  uncommitted file under `specs/tools`, `specs/templates` or `.claude` as engine drift, while the
  engine (`cmdInstall`) only checks its engine files. The new, still uncommitted
  `ci-workflow.test.mjs` made it fail locally. The test now checks the same paths as the engine.
- T-8 was added after the first push run (c9e648b, run 47371159120) failed in five jobs; see
  design.md, Alternatives & Decisions. T-8 sits above T-7 because T-7 repeats with a new push.
- T-7 took three pushes. On c9e648b, 5 jobs were red (T-8). On a84ba9f, only the `gradlew` mode
  was still red: the commit tool used with `core.filemode=false` dropped the staged mode twice. On
  67d653b, a plain `git commit` of the staged mode, push run 47483037661 and manual run 47483951042
  are both green. Output: `check-runs.out.txt`.
- T-1 was blocked once: the spec hook protects `specs/tools` while a ticket is on autopilot. The
  maintainer turned autopilot off (2026-12-04 14:02), and the ticket continues without it.
