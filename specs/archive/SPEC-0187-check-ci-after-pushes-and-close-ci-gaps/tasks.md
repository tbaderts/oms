# Tasks — SPEC-0187: Check CI after pushes and close CI gaps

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
> 7. Last task: `Run the policy check` with verify: `node specs/tools/spec.mjs check` exits 0. The
>    full `spec verify` run comes at the verify stage, after the reviews
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.omslab.core…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Write the `push` command test-first: the logic with a stand-in `gh` and clock, then the process tests for exit codes and a missing or signed-out `gh` (AC-1, AC-2, AC-3)
  - files: tools/ci-status/ci-status.test.mjs, tools/ci-status/ci-status.mjs
  - verify: `node --test --test-name-pattern="^push" tools/ci-status/ci-status.test.mjs` passes
- [x] **T-2** Write the `nightly` command and its `--hook` mode test-first, with a `gh` that hangs, is missing or is signed out (AC-4, AC-5)
  - files: tools/ci-status/ci-status.test.mjs, tools/ci-status/ci-status.mjs
  - verify: `node --test --test-name-pattern="^nightly" tools/ci-status/ci-status.test.mjs` passes
- [x] **T-3** Register the SessionStart hook: first the changed and the new test in the hook check, then the settings (AC-4, AC-5)
  - files: tools/spec-hooks/check-hooks.test.mjs, .claude/settings.json
  - verify: `node --test tools/spec-hooks/check-hooks.test.mjs` passes
- [x] **T-4** Add the rule to the Git Workflow section of CLAUDE.md, test first (AC-8)
  - files: tools/ci-status/ci-status.test.mjs, CLAUDE.md
  - verify: `node --test --test-name-pattern="^CLAUDE.md" tools/ci-status/ci-status.test.mjs` passes
- [x] **T-5** Autopilot off for this task only: write the guard and the AC-6 test (red), add the checks to `build.yml`, add the new tests to spec-tooling in `specs/config.json`, autopilot on again (AC-6, AC-7)
  - files: specs/tools/ci-workflow.test.mjs, specs/config.json, .github/workflows/build.yml
  - verify: `node --test specs/tools/ci-workflow.test.mjs` passes, and `spec status SPEC-0187` shows autopilot on for this session
- [x] **T-6** Update the CI/CD page and the knowledge-base log, test first (AC-9)
  - files: tools/ci-status/ci-status.test.mjs, oms-knowledge-base/delivery/ci-cd.md, oms-knowledge-base/log.md
  - verify: `node --test tools/ci-status/ci-status.test.mjs`, `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs` all exit 0
- [x] **T-7** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-5 needs autopilot off, because the hook denies edits to `specs/tools/` and `specs/config.json`
  while a ticket is on autopilot. The approved design includes this step.
- The command is tried on the ticket's own commit after the push (design, Test Strategy).
