# Tasks — SPEC-0121: Run the KB checks in spec verify (TD-14)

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

- [x] **T-1** Write tools/docs-check/test/kb-gate.test.mjs and run it red: the config and template cases fail, the fast-checks and broken-KB cases pass (AC-1, AC-2, AC-3, AC-4)
  - files: tools/docs-check/test/kb-gate.test.mjs
  - verify: `node --test test/kb-gate.test.mjs` in tools/docs-check fails exactly on "the knowledge base module verifies with the KB checks" and "the design template names classes that exist"
- [x] **T-2** Write gate-config.patch (specs/config.json oms-knowledge-base verify; specs/templates/design.md example) in the ticket folder (AC-1, AC-4)
  - files: specs/changes/SPEC-0121-run-the-kb-checks-in-spec-verify-td-14/gate-config.patch
  - verify: `git apply --check specs/changes/SPEC-0121-run-the-kb-checks-in-spec-verify-td-14/gate-config.patch` exits 0
- [x] **T-3** Resolve TD-14 in the register, update delivery/ci-cd.md's knowledge-base row, add a log.md entry (AC-5)
  - files: oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/delivery/ci-cd.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors and the register has no "| TD-14 |" row
- [x] **T-4** Block for the human to apply gate-config.patch, then confirm it is applied (AC-1, AC-4)
  - verify: `node --test test/kb-gate.test.mjs` in tools/docs-check passes all four cases after `git apply`
- [x] **T-5** Run spec verify; its evidence shows the five oms-knowledge-base commands and the spec-tooling tests passing (AC-2, AC-5)
  - verify: `node specs/tools/spec.mjs verify SPEC-0121` exits 0

## Notes

- T-4 needs a human: agents cannot edit specs/config.json or specs/templates (hook). The ticket blocks with the `git apply` command.
