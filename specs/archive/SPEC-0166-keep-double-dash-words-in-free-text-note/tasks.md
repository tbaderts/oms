# Tasks — SPEC-0166: Keep double-dash words in free-text notes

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

- [x] **T-1** Add the SPEC-0166 test group and write the failing tests for notes, block reasons, `request-changes` with and without `--by`, reopen/withdraw/step and `set title`; then add `TEXT_COMMANDS` and the `declared` parameter of `parseArgs`, and pass `TEXT_COMMANDS.get(cmd)` from `main()` (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0166 AC-[1-7]"` in specs/tools passes; the tests failed before the change
- [x] **T-2** Write the tests that a note without text still fails with its usage and that commands without free text read their options as before, and keep them green (AC-8, AC-9)
  - files: specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern "SPEC-0166 AC-[89]|SPEC-0153 AC-2"` in specs/tools passes
- [x] **T-3** Add the free-text line to `HELP` and the sentence to `specs/README.md` (AC-1)
  - files: specs/tools/spec.mjs, specs/README.md
  - verify: `node specs/tools/spec.mjs help` prints the free-text line, and `specs/README.md` says that a `--word` in free text is stored as written
- [x] **T-4** Install the engine into developer-cockpit and knowledge-server and copy the README (AC-10)
  - files: ../developer-cockpit/specs/tools/spec.mjs, ../knowledge-server/specs/tools/spec.mjs, ../developer-cockpit/specs/README.md, ../knowledge-server/specs/README.md
  - verify: `node specs/tools/spec.mjs install ../developer-cockpit --check` and `… ../knowledge-server --check` exit 0
- [x] **T-5** Run the whole engine suite and the hook check
  - files: none
  - verify: `node --test` in specs/tools passes in full, and `node --test tools/spec-hooks/check-hooks.test.mjs` passes
- [x] **T-6** Run spec verify
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0166` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
