# Tasks — SPEC-0154: Show live progress of spec verify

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

- [x] **T-1** Add the fixture (`verifyRepo`, `wait.mjs`, `startVerify`, `verifyOf`, `until`, `release`) and the failing AC-1 and AC-4 tests; then add `progressFile`, `readProgress`, `writeProgress`, let `cmdVerify` build its plan first and write the progress at the start, before each command and at the end, and add `verifyProgress` and the `verify` field to `ticketJson` (AC-1, AC-4)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0154 AC-[14]\)"` in specs/tools passes (both failed before the engine change), and "SPEC-0126 AC-3" still passes
- [x] **T-2** Write the failing AC-3 test, then add `median` and `expectedDurations` and put each command's expected duration into the plan (AC-3)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0154 AC-3\)"` in specs/tools passes
- [x] **T-3** Write the failing AC-2 and AC-5 tests, then add `alive`, the `interrupted` state, `fmtDuration` and the `verify:` line of `cmdStatus` (AC-2, AC-5)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0154 AC-[25]\)"` in specs/tools passes
- [x] **T-4** Write the failing AC-6 and AC-7 tests, then add `cmdStep` with its `main` case and `HELP` line, show the announced step in `verifyProgress` and `cmdStatus`, and clear it in `cmdAdvance` and `cmdReopen` (AC-6, AC-7)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0154 AC-[67]\)"` in specs/tools passes
- [x] **T-5** Write the failing AC-8 test, then delete the progress file in `moveToArchive` and ignore it in `.gitignore`; add the two extra cases from the design (a step during a live run, a half-written file) (AC-8)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs, .gitignore
  - verify: `node --test --test-name-pattern "SPEC-0154"` in specs/tools passes for AC-1 to AC-8
- [x] **T-6** Adjust `oms config keeps SPEC ids and an unchanged list (SPEC-0086 AC-1)` for the additive `verify` field (AC-9)
  - files: specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern "SPEC-0086 AC-1"` in specs/tools passes
- [x] **T-7** Write the failing documentation half of the AC-9 test, then update specs/README.md (commands block, the `--json` comment, a section "Following a verification") and the spec-verify skill (the run's progress, `spec step` at each step) (AC-9)
  - files: specs/tools/spec.test.mjs, specs/README.md, .claude/skills/spec-verify/SKILL.md
  - verify: `node --test --test-name-pattern "describe following a verification"` fails only on the knowledge-base page, and "the installed skills and reviewer name no OMS paths" passes
- [x] **T-8** Update the knowledge-base overview: a running verification can be followed with `spec status` or in the cockpit (AC-9)
  - files: oms-knowledge-base/delivery/spec-driven-development.md
  - verify: `node --test --test-name-pattern "describe following a verification"` in specs/tools passes, and `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-9** Write the sibling half of the AC-9 test, then refresh the engine and the skill in developer-cockpit and knowledge-server with `spec install`, add the ignore rule to both `.gitignore` files and copy specs/README.md to both (AC-9)
  - files: specs/tools/spec.test.mjs, the installed engine files, .gitignore and specs/README.md in ../developer-cockpit and ../knowledge-server
  - verify: `node --test --test-name-pattern "has the progress-aware engine"` in specs/tools passes (it failed before the refresh), and `node specs/tools/spec.mjs install ../developer-cockpit --check` and `… ../knowledge-server --check` exit 0
- [x] **T-10** Run the whole engine test suite and the hook registration check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node --test` in specs/tools and `node --test tools/spec-hooks/check-hooks.test.mjs` from the repository root both pass
- [x] **T-11** Run spec verify, and read its progress from a second shell while it runs (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none (what `spec status` showed during the run is recorded in verification.md)
  - verify: `node specs/tools/spec.mjs verify SPEC-0154` exits 0, and `node specs/tools/spec.mjs status SPEC-0154` during the run printed a `verify:    running` line that names the running command

- [x] **T-12** Fix the independent review's engine findings, test first: `spec step` and the reader accept only the four step names (not inherited names such as `constructor`); `spec step` after an interrupted run is refused with "run spec verify again"; `expectedDurations` skips malformed command entries (AC-3, AC-6)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0154"` in specs/tools passes, with `constructor`, `toString` and `__proto__` refused in the AC-6 test and the new interrupted-run case (both failed before the fix)
- [x] **T-13** Correct the documentation: the cockpit can read the `verify` field (DC-0012) but does not show it yet; the progress file is also rewritten when an announced step ends; the hook's evidence message; an announced step is not shown while the ticket is blocked (AC-9)
  - files: specs/README.md, .claude/skills/spec-verify/SKILL.md, oms-knowledge-base/delivery/spec-driven-development.md, specs/tools/spec.mjs, the siblings' installed engine and README
  - verify: `node --test --test-name-pattern "SPEC-0154 AC-9"` in specs/tools passes, okf-check and docs-check exit 0, and both `install --check` exit 0
- [x] **T-14** Run the whole engine test suite, the hook registration check and spec verify on the final code (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node --test tools/spec-hooks/check-hooks.test.mjs` passes and `node specs/tools/spec.mjs verify SPEC-0154` exits 0

## Notes

- T-12 to T-14 were added after the independent review (reopened at implement on 2026-12-19).

- T-1 to T-7 and T-9 edit files under `specs/tools`, which the PreToolUse hook denies while any
  ticket is on autopilot. They run with this ticket's autopilot off (the requester's switch), and
  the ticket is blocked if another session's ticket is on autopilot at that time.
- The working tree still holds the uncommitted changes of SPEC-0153 and SPEC-0157 in the same
  files. This ticket builds on them.
- T-9 writes into the two sibling checkouts. Those changes stay uncommitted there for the requester.
- T-11 is also the first real use: from the verify stage on, this ticket's own steps are announced
  with `spec step`.
- T-8 is listed under AC-9 as the documentation slice; the knowledge-base page is also required
  by P-19.
