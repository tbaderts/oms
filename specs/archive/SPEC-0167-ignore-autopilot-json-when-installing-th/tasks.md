# Tasks — SPEC-0167: Ignore .autopilot.json when installing the engine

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

- [x] **T-1** Write `install ignores the engine's local files`, `install keeps what .gitignore holds`, `install adds only the missing ignore line` and `a second install leaves .gitignore alone` failing. Then add `IGNORE_LINES`, `missingIgnoreLines` and `withIgnoreLines`, and let `spec install` write `.gitignore` when a line is missing (AC-1, AC-2, AC-3, AC-4)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern "SPEC-0167|SPEC-0086" spec.test.mjs` passes
- [x] **T-2** Write `install --check names a missing ignore line` and `a commented or negated ignore line does not count` failing. Then let `spec install --check` report the missing lines next to the differing files and exit 1 (AC-5, AC-6, AC-7)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern "SPEC-0167|install --check" spec.test.mjs` passes
- [x] **T-3** Change the three passages of `specs/README.md`, extend the test of the README and the two sibling tests with the ignore lines, install the engine into developer-cockpit and knowledge-server and copy the README there (AC-8)
  - files: specs/README.md, specs/tools/spec.test.mjs, ../developer-cockpit, ../knowledge-server
  - verify: `node specs/tools/spec.mjs install <repo> --check` exits 0 for both, `git diff .gitignore` in both adds one line and removes none, and `cd specs/tools && node --test --test-name-pattern "install" spec.test.mjs` passes
- [x] **T-4** Run the policy check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8)
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
- After the reviews: a `.gitignore` that is a link or a folder is refused before anything is written, with and
  without `--check`, because git does not read it; the CLI help names the ignore lines.
