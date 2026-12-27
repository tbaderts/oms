# Tasks — SPEC-0112: Scope the spec hook block to its own ticket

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

- [x] **T-1** Add the `setStatus` fixture helper and the failing AC-1/AC-2 tests, then extract `moduleFolders` and scope the early rules to the owning early ticket in `hookPreTool` (AC-1, AC-2)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0112 AC-[12]"` in specs/tools passes (AC-1 failed before the spec.mjs change)
- [x] **T-2** Write the AC-3 and AC-4 tests (every module of the ticket at design and plan; a module's name and cwd folders) and make them green (AC-3, AC-4)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0112 AC-[34]"` in specs/tools passes
- [x] **T-3** Write the AC-5 and AC-6 tests (the owning ticket is named; a no-modules ticket blocks every early path) and make them green (AC-5, AC-6)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0112 AC-[56]"` in specs/tools passes
- [x] **T-4** Write the AC-7 test (no block after the plan gate; P-03, tooling and knowledge-base decisions identical to the HEAD engine) and make it green (AC-7)
  - files: specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern "SPEC-0112 AC-7"` in specs/tools passes
- [x] **T-5** Update the Hooks section of specs/README.md: `early` rules apply only inside an early autopilot ticket's module folders, or everywhere while it has no modules (AC-1, AC-6)
  - files: specs/README.md
  - verify: `grep -n "module folders" specs/README.md` shows the Hooks table row and the "New hook rule" bullet
- [x] **T-6** Refresh the installed engine in the sibling repositories and run the whole spec-tooling suite (AC-1)
  - files: ../developer-cockpit/specs/tools/spec.mjs, ../knowledge-server/specs/tools/spec.mjs (written by `spec install`)
  - verify: `node specs/tools/spec.mjs install ../developer-cockpit --check` and `node specs/tools/spec.mjs install ../knowledge-server --check` exit 0, and `node --test` in specs/tools passes in full
- [x] **T-7** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7)
  - files: specs/changes/SPEC-0112-scope-the-spec-hook-block-to-its-own-tic/evidence/
  - verify: `node specs/tools/spec.mjs verify SPEC-0112` exits 0

## Notes

- Editing specs/tools/ is denied by the hook while any ticket is on autopilot, SPEC-0112 included. If the hook denies an edit, block the ticket and ask the requester to turn autopilot off.
- T-7 is run by the coordinating session, not the implementing agent.
- While writing this plan, a shell quoting slip ran `spec install ../developer-cockpit` once with the unchanged engine; it only rewrote `developer-cockpit/specs/tools/.spec-tooling` (provenance line). T-6 rewrites it anyway.
