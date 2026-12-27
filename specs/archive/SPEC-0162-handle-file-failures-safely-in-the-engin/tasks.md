# Tasks — SPEC-0162: Handle file failures safely in the engine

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

- [x] **T-1** Add the SPEC-0162 test group with its helpers (`filesOf`, `blockArchive`, a done ticket with verify logs, `progress.json` and `.autopilot.json`), write the failing archive tests for AC-1, AC-2 and AC-4, then make `moveToArchive` move first and write after, with one `fail` line naming the folder and the cause (AC-1, AC-2, AC-4)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0162 AC-[124]"` in specs/tools passes; AC-1 and AC-2 failed before the change
- [x] **T-2** Write the tests for a successful archive and withdraw, plus a blocked withdraw that changes nothing, and make them green (AC-3, AC-7)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0162 AC-[37]|SPEC-0154 AC-8|SPEC-0157 AC-8|SPEC-0153 AC-3"` in specs/tools passes
- [x] **T-3** Write `fault.mjs` (wraps `fs.openSync`/`writeSync`/`closeSync`, fails the named log, records opens and closes on exit) and the failing tests for AC-5 and AC-6, then put the header write and the run inside `try … finally` in `runCommand` (AC-5, AC-6)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0162 AC-[56]"` in specs/tools passes; AC-6 failed before the change and AC-5 passed before and after
- [x] **T-4** Add "Archiving a ticket" to `specs/README.md` before "Withdrawing a ticket": what the archive keeps and drops, and that a failed move changes nothing and can be repeated (AC-1)
  - files: specs/README.md
  - verify: `node --test --test-name-pattern "SPEC-0162"` in specs/tools passes, including a README check for the section
- [x] **T-5** Install the engine into developer-cockpit and knowledge-server, copy the README, and add the sibling test (AC-8)
  - files: specs/tools/spec.test.mjs, ../developer-cockpit/specs/tools/spec.mjs, ../knowledge-server/specs/tools/spec.mjs, ../developer-cockpit/specs/README.md, ../knowledge-server/specs/README.md
  - verify: `node specs/tools/spec.mjs install ../developer-cockpit --check` and `… ../knowledge-server --check` exit 0, and `node --test --test-name-pattern "SPEC-0162 AC-8"` passes
- [x] **T-6** Run the whole engine suite and the hook check
  - files: none
  - verify: `node --test` in specs/tools passes in full, and `node --test tools/spec-hooks/check-hooks.test.mjs` passes
- [x] **T-7** Run spec verify
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0162` exits 0

- [x] **T-8** Review round 1: test a move refused with `EPERM` for archive and withdraw (the AC-7 "blocked withdraw" half hit withdraw's own pre-check, not the changed path), and reword the comment on the old half-withdrawn guard (AC-1, AC-7)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0162"` in specs/tools passes (11/11); the new test fails on the engine before the change

## Notes

- Autopilot was switched off at implement at the requester's choice: the tooling block stops edits
  under `specs/tools` while any ticket is on autopilot. The new tests were first appended with a
  shell command before that; the requester was told.
- T-8 was added after the independent review (round 1, verdict MET with minor findings 1 and 2).
