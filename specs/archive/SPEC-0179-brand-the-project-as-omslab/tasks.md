# Tasks — SPEC-0179: Brand the project as OMSLab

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
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Replace `AcmeLogo` by `OmsLabLogo` with the flask, in the colours of the tokens (AC-4)
  - files: oms-ui/frontend/src/components/OmsLabLogo.tsx, OmsLabLogo.test.tsx, theme/_tokens.scss (comment)
  - verify: `npm --prefix oms-ui/frontend test -- OmsLabLogo styleRules` passes
- [x] **T-2** Show the new logo in the header and OMSLab in the footer (AC-1, AC-2)
  - files: oms-ui/frontend/src/App.tsx, App.test.jsx, App.footer.test.tsx
  - verify: `npm --prefix oms-ui/frontend test -- App.test App.footer` passes, after failing on the old brand
- [x] **T-3** Give the browser tab the title, description and flask (AC-3)
  - files: oms-ui/frontend/index.html, public/favicon.svg, oms-ui/src/test/java/org/example/omsui/StaticFrontendTest.java
  - verify: `cd oms-ui && ./gradlew test --tests '*StaticFrontendTest'` passes, after `theTabIsOmsLab` failed
- [x] **T-4** Update the knowledge base pages and the log (AC-6)
  - files: oms-knowledge-base/index.md, ui/admin-ui.md, ui/design-system.md, log.md
  - verify: `okf-check`, `check-kb-refs` and `docs-check` report no error
- [x] **T-5** Present OMSLab in the README, with the banner and the two logo files (AC-5, AC-6)
  - files: README.md, .github/readme/*.svg, tools/docs-check/test/repo.test.mjs
  - verify: `npm --prefix tools/docs-check test` passes, after the three new checks failed
- [x] **T-6** Look at the built admin tool's header, footer and tab icon in a browser (AC-1, AC-4)
  - verify: a screenshot of the build shows the flask and "OMSLab" in the header, not cut off, and the new footer
- [x] **T-7** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
