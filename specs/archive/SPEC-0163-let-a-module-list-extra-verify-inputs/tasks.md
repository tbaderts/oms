# Tasks — SPEC-0163: Let a module list extra verify inputs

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

- [x] **T-1** Add the SPEC-0163 test group and write the failing tests for a file input: it re-runs its module, leaves other modules reused, and makes the evidence stale; then add `moduleInputs` and `inputError` and list the inputs in `fingerprint` (AC-1, AC-2, AC-3)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0163 AC-[123]\)"` in specs/tools passes; the tests failed before the change
- [x] **T-2** Write the tests for folder inputs (changed, added, deleted, ignored files), reuse across commits and line endings, evidence from the engine before this change, a missing input, and ticket folders inside an input; make them green (AC-4, AC-5, AC-6, AC-7, AC-9)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0163 AC-[45679]\)"` in specs/tools passes
- [x] **T-3** Write the failing test for invalid entries (outside the repository, not a string, not a list), then validate the inputs at the start of `cmdVerify`, before anything is written or run (AC-8)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0163 AC-8\)"` in specs/tools passes; the test failed before the change
- [x] **T-4** Write the failing test on this repository's configuration, then declare the inputs of spec-tooling and oms-knowledge-base (AC-10)
  - files: specs/tools/spec.test.mjs, specs/config.json
  - verify: `node --test --test-name-pattern "SPEC-0163 AC-10\)"` in specs/tools passes; the test failed before the change
- [x] **T-5** Describe `inputs` in the README: "Re-running a verification" and "Extending" (AC-1, AC-10)
  - files: specs/README.md
  - verify: `node --test --test-name-pattern "README"` in specs/tools passes, and the section names `inputs` and what still needs `--all`
- [x] **T-6** Write the sibling test, then install the engine into developer-cockpit and knowledge-server and bring their README up to date (AC-11)
  - files: specs/tools/spec.test.mjs, ../developer-cockpit/specs/tools/spec.mjs, ../knowledge-server/specs/tools/spec.mjs, ../developer-cockpit/specs/README.md, ../knowledge-server/specs/README.md
  - verify: `node --test --test-name-pattern "SPEC-0163 AC-11\)"` in specs/tools passes, and `node specs/tools/spec.mjs install <repo> --check` exits 0 for both
- [x] **T-7** Run spec verify
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0163` exits 0

## Notes

- AC-6's test takes the engine before this change from the pinned commit `5174520`, not from `HEAD`
  as the design first said: once this ticket is committed, `HEAD` holds the new engine and the test would
  prove nothing. The SPEC-0155 test pins its legacy engine the same way.
