# Tasks — SPEC-0126: Run lint in the oms-ui verify commands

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

Tool tests run in `specs/tools` with `node --test`. The implement stage runs with autopilot off: the
autopilot hook refuses edits to `specs/config.json` and `specs/tools/` (proposal, resolved question 3).

- [x] **T-1** Pin oms-ui's verify commands: write the failing test "oms-ui's verify runs its tests, lint and the gradle check (SPEC-0126 AC-1)", then add `npm run lint` to oms-ui's verify in `specs/config.json`, make it green (AC-1)
  - files: specs/tools/spec.test.mjs, specs/config.json
  - verify: `node --test --test-name-pattern="SPEC-0126 AC-1"` (in specs/tools) passes
- [x] **T-2** Add the test "a failing verify command fails verify and is recorded (SPEC-0126 AC-3)" (it pins existing engine behaviour, so it may pass at once) (AC-3)
  - files: specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern="SPEC-0126 AC-3"` (in specs/tools) passes
- [x] **T-3** Add the test "oms-ui lint fails on an error and passes on warnings (SPEC-0126 AC-3, AC-4)": ESLint over stdin probes with the project's config, and `npm run lint` on the tree (AC-3, AC-4)
  - files: specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern="SPEC-0126"` (in specs/tools) passes, with the lint test not skipped
- [x] **T-4** Say lint is part of oms-ui's spec verify: the `eslint.config.mjs` header, `oms-ui/README.md`, KB `architecture/context/oms-ui.md` (AC-2)
  - files: oms-ui/frontend/eslint.config.mjs, oms-ui/README.md, oms-knowledge-base/architecture/context/oms-ui.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` (from the repository root) reports 0 errors, and `grep -rn "on demand only" oms-knowledge-base/architecture/context/oms-ui.md` finds nothing
- [x] **T-5** Run the whole tooling suite and spec verify; the evidence shows `npm run lint` with exit code 0 (AC-2)
  - verify: `node --test` (in specs/tools) passes, and `node specs/tools/spec.mjs verify SPEC-0126` exits 0 with `npm run lint` in `evidence/last-run.json` at exit code 0

## Notes

- Autopilot is switched off before T-1 and stays off to the end; the requester reviews the diff.
