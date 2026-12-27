# Tasks — SPEC-0164: Keep a duration history per verify command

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

- [x] **T-1** Write `every executed command is added to the history`, `a reused module adds no history`, `the history keeps the 50 latest executions of a command` and `two runs that end together both reach the history` failing. Then turn `queueDir` into `sharedDir(name)`, add `recordDuration` and call it in `runCommand` (AC-2, AC-3, AC-7, AC-8)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern "SPEC-0164" spec.test.mjs` passes, and `cd specs/tools && node --test queue.test.mjs` passes
- [x] **T-2** Write `the expected time follows the latest executions`, `failed executions are recorded and not used`, `without history the estimate comes from the tickets, without reused entries` and `a first run has no estimate` failing. Then let `expectedDurations` read the history first and the tickets' `last-run.json` only without it (AC-1, AC-4, AC-5, AC-6)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern "SPEC-0164|SPEC-0154" spec.test.mjs` passes
- [x] **T-3** Write `a damaged history does not stop a run` and `the history is invisible to git and to the evidence`, and make them pass (AC-9, AC-10)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern "SPEC-0164" spec.test.mjs` passes
- [x] **T-4** Describe the estimate and the history in `specs/README.md`, add the `log.md` entry, install the engine into developer-cockpit and knowledge-server and copy the README there (AC-11)
  - files: specs/README.md, oms-knowledge-base/log.md, ../developer-cockpit, ../knowledge-server
  - verify: `node specs/tools/spec.mjs install <repo> --check` exits 0 for both, and `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-5** Run the policy check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11)
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
