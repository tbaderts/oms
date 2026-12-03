# Tasks — SPEC-0090: Generate compact client order ids in order entry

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

- [x] **T-1** Write the failing generator tests in `compact clOrdId (SPEC-0090)`: format and length, local date, 100,000 distinct, two generators disjoint, no Web Crypto (AC-1, AC-2, AC-3, AC-4, AC-5)
  - files: oms-ui/frontend/src/services/orderTicket.test.ts
  - verify: `cd oms-ui/frontend && npx react-scripts test --watchAll=false orderTicket` fails only in the new `compact clOrdId (SPEC-0090)` tests (red)
- [x] **T-2** Implement `createClOrdIdGenerator` (Crockford base32, per-tab random base plus counter, local YYMMDD, Math.random fallback) and use it in `newTicket` (AC-1, AC-2, AC-3, AC-4, AC-5)
  - files: oms-ui/frontend/src/services/orderTicket.ts
  - verify: `cd oms-ui/frontend && npx react-scripts test --watchAll=false orderTicket` passes
- [x] **T-3** Tighten the OrderEntry component tests to the compact format on submit, retry, new order and reset (AC-6, AC-7)
  - files: oms-ui/frontend/src/components/OrderEntry.test.tsx
  - verify: `cd oms-ui/frontend && npx react-scripts test --watchAll=false OrderEntry` passes
- [x] **T-4** Update the clOrdId description in the order entry knowledge base page
  - files: oms-knowledge-base/ui/order-entry.md
  - verify: `grep -c "UI-<uuid>" oms-knowledge-base/ui/order-entry.md` prints 0, the page names `UI-YYMMDD-XXXXXXXX`, and `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors
- [x] **T-6** Test the Web Crypto branch of the random base with a stubbed `crypto.getRandomValues`, and show the AC-5 test really switches from crypto to the fallback (AC-1, AC-3, AC-4, AC-5)
  - files: oms-ui/frontend/src/services/orderTicket.test.ts
  - verify: `cd oms-ui/frontend && npx react-scripts test --watchAll=false orderTicket` passes, including `draws its base from Web Crypto when the browser has it`
- [x] **T-5** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0090` exits 0

## Notes

T-3 only strengthens existing SPEC-0072 tests; written after T-2 they are green by construction, so
their red check is that the stricter assertion fails against the old `UI-<uuid>` generator.

T-6 was added in verify (reopened to implement): the spec-reviewer found that Jest's jsdom 16 has
no `crypto`, so every test ran the `Math.random` fallback and the Web Crypto branch that real
browsers take was never executed. T-6 covers it with a stub; T-5 is re-run after it.
