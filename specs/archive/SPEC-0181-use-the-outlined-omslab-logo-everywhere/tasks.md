# Tasks — SPEC-0181: Use the outlined OMSLab logo everywhere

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

- [x] **T-1** Draw the name with the two letter paths in the header logo, and size it to the new view box (AC-2, AC-3)
  - files: oms-ui/frontend/src/components/OmsLabLogo.tsx, OmsLabLogo.test.tsx, oms-ui/frontend/src/App.tsx, App.test.jsx
  - verify: `cd oms-ui/frontend && npx vitest run src/components/OmsLabLogo.test.tsx src/App.test.jsx src/theme/styleRules.test.ts` passes
- [x] **T-2** Give the favicon the simplified flask with two steps (AC-4, AC-5)
  - files: oms-ui/frontend/public/favicon.svg, oms-ui/src/test/java/org/omslab/ui/StaticFrontendTest.java
  - verify: `cd oms-ui && ./gradlew test --tests 'org.omslab.ui.StaticFrontendTest'` passes
- [x] **T-3** Use the letter paths in the banner and the two logo files, and add the avatar and the link preview (AC-1, AC-4, AC-5, AC-6, AC-7)
  - files: .github/readme/omslab-*.svg, tools/docs-check/test/repo.test.mjs
  - verify: `npm --prefix tools/docs-check test` passes, with the tests on the lettering, the flask and the logo files
- [x] **T-4** Update the knowledge base pages on the logo
  - files: oms-knowledge-base/ui/design-system.md, ui/admin-ui.md, log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` report no error
- [x] **T-5** Look at the header in the built front end, and export the avatar and the link preview as PNG for the maintainer (AC-3, AC-7)
  - verify: the screenshot shows the whole logo in a header of 56 px; the PNGs are 1024 × 1024 and 1280 × 640 and their last row of pixels is `#0e1318`
- [x] **T-6** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

T-1 comes before T-3, because the check on the lettering also reads the component.
