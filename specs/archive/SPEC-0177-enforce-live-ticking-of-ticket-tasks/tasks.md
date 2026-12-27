# Tasks — SPEC-0177: Enforce live ticking of ticket tasks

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
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Refuse a line that ticks a box with `sed -i` and advances: the failing test, `ticksAndAdvances`, its call in `hookPreTool` and the message (AC-1)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern='SPEC-0177 AC-1' spec.test.mjs` passes
- [x] **T-2** Recognise the file in a variable, by a wildcard and after `cd`, and a tick by `perl -i`, a Python script, a redirection or `tee` (AC-2)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern='SPEC-0177 AC-2' spec.test.mjs` passes
- [x] **T-3** Recognise `advance` through a shell function, a variable and `bash -c`, and the PowerShell form (AC-3)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern='SPEC-0177 AC-3' spec.test.mjs` passes
- [x] **T-4** Pin the lines that stay allowed: ticking alone, advancing alone, reading, open boxes, mentions, an open quote (AC-4, AC-5, AC-6)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern='SPEC-0177 AC-[456]' spec.test.mjs` passes
- [x] **T-5** Send a combined line through the registered hook (AC-7)
  - files: tools/spec-hooks/check-hooks.test.mjs
  - verify: `node --test tools/spec-hooks/check-hooks.test.mjs` passes
- [x] **T-6** State the rule in the `spec-implement` skill, in `specs/README.md` (Hooks) and in the knowledge base with a log entry
  - files: .claude/skills/spec-implement/SKILL.md, specs/README.md, oms-knowledge-base/delivery/spec-driven-development.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` report 0 errors
- [x] **T-7** Install the engine into developer-cockpit and knowledge-server and copy `specs/README.md` there (AC-8)
  - files: ../developer-cockpit/specs, ../developer-cockpit/.claude, ../knowledge-server/specs, ../knowledge-server/.claude
  - verify: `node specs/tools/spec.mjs install ../developer-cockpit --check` and the same for `../knowledge-server` exit 0; the whole suite passes, `cd specs/tools && node --test`
- [x] **T-8** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- **T-1 starts after SPEC-0165 is committed.** Both change `hookPreTool` and its reader. Before the first test, the names the
  design uses (`readLine`, `writes`, `docs`, `values`, `shellText`, `onlyTakesText`) are checked against that commit.
- `spec install` leaves an existing `specs/README.md` alone, so T-7 copies it.
- Each box is ticked in a call of its own, as this ticket asks.
- The run of the whole suite moved from T-4 to T-7. It has 14 tests that compare the siblings' copies with this engine, so it
  cannot pass before the installation. After T-4 those 14 were its only failures (275 of 289 passed).
- The rule as built was measured again on the lines of past sessions: it refuses 35 of the 57 and 36 of all 610, as the prototype.
- SPEC-0165's final reader counts `sed` and `Set-Content` as programs that take text, so `ticksBox` looks at them itself.
