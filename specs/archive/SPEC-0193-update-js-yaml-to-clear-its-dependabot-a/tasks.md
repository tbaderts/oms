# Tasks — SPEC-0193: Update js-yaml to clear its Dependabot alerts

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
>   - verify: `./gradlew test --tests 'org.omslab.core…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Update js-yaml in tools/okf-check (AC-2, AC-5)
  - files: tools/okf-check/package-lock.json
  - verify: `npm ci` exits 0 and `npm ls js-yaml --all` lists only 4.3.3 or a later 4.x (4.3.2 before); the output of `okf-check` for the knowledge base is identical before and after
- [x] **T-2** Update js-yaml in oms-ui/frontend (AC-1)
  - files: oms-ui/frontend/package-lock.json
  - verify: `npm ci` exits 0 and `npm ls js-yaml --all` lists only 4.3.3 or a later 4.x (4.3.2 before)
- [x] **T-3** Compare both lock files with `HEAD` (AC-3)
  - files: none
  - verify: the one-off comparison of all names and versions shows only `js-yaml` 4.3.2 → 4.3.3
- [x] **T-4** Run the checks that use js-yaml (AC-4)
  - files: none
  - verify: `npm run lint` in oms-ui/frontend, `npm --prefix tools/okf-check test` and `node --test specs/tools/ci-workflow.test.mjs` exit 0
- [x] **T-5** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

The full test suites run in the verify stage.
