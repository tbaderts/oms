# Tasks — SPEC-0122: Add an MIT license to the repository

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

- [x] **T-1** Write the fixture licence tests and add the LICENSE rule, ConfigError and root.sectionLinks to docs-check (AC-4, AC-5)
  - files: tools/docs-check/test/docs-check.test.mjs, tools/docs-check/test/fixtures/valid/{LICENSE,README.md,pkg/package.json,docs-check.config.json}, tools/docs-check/docs-check.mjs
  - verify: `node --test test/docs-check.test.mjs` in tools/docs-check passes, including the tests "licence: missing, altered, unlinked or undeclared" and "licence: only MIT is supported"
- [x] **T-2** Write the repository licence tests, then add LICENSE, the README License section, the package.json fields and the docs-check config (AC-1, AC-2, AC-3)
  - files: tools/docs-check/test/repo.test.mjs, LICENSE, README.md, package.json, mission-control/package.json, oms-ui/frontend/package.json, tools/okf-check/package.json, tools/docs-check/package.json, tools/docs-check/docs-check.config.json
  - verify: `npm test` in tools/docs-check passes, and `node tools/docs-check/docs-check.mjs` from the repository root exits 0
- [x] **T-3** Document the rule and log the change (AC-2)
  - files: tools/docs-check/README.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors and docs-check exits 0
- [x] **T-4** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5)
  - verify: `node specs/tools/spec.mjs verify SPEC-0122` exits 0

## Notes

T-1 before T-2: the repository tests need the rule. The tests in each task are written and seen failing first.
