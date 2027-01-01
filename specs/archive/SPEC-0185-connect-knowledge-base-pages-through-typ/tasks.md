# Tasks — SPEC-0185: Connect knowledge base pages through typed relations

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

- [x] **T-1** Report wrong relation names, forms, targets and types as `OMS-REL` (AC-1, AC-2)
  - files: tools/okf-check/okf-check.mjs, tools/okf-check/test/okf-check.test.mjs
  - verify: `cd tools/okf-check && node --test --test-name-pattern "^relations:" test/okf-check.test.mjs` passes with 2 tests
- [x] **T-2** Warn about a page without a relation (`OMS-UNRELATED`) (AC-3)
  - files: tools/okf-check/okf-check.mjs, tools/okf-check/test/report.test.mjs, fixtures if their warnings change
  - verify: `cd tools/okf-check && node --test test/report.test.mjs test/okf-check.test.mjs` passes, the new test among them
- [x] **T-3** Accept `verified` and check its form (AC-5)
  - files: tools/okf-check/okf-check.mjs, tools/okf-check/test/okf-check.test.mjs
  - verify: `cd tools/okf-check && node --test --test-name-pattern "verified records reviews" test/okf-check.test.mjs` passes
- [x] **T-4** Write the tests of the real bundle and add the relations of the design's map to the pages (AC-4, AC-7)
  - files: tools/okf-check/test/kb-content.test.mjs, the pages of the map
  - verify: `cd tools/okf-check && node --test --test-name-pattern "can have a relation|leads to its specification" test/kb-content.test.mjs` passes, and `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors and one `OMS-UNRELATED`
- [x] **T-5** Document relations, reviews and the new rules: conventions, schema and constraints, README of okf-check (AC-8)
  - files: oms-knowledge-base/okf-conventions.md, oms-knowledge-base/semantic-layer/schema-and-constraints.md, tools/okf-check/README.md, tools/okf-check/test/kb-content.test.mjs
  - verify: `grep -rn "OMS-UNVERIFIED" tools/okf-check oms-knowledge-base --include=*.md --include=*.mjs --exclude-dir=node_modules` finds nothing but the suggestions page (corrected in T-6) and the test that forbids the name, and `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors
- [x] **T-6** Correct the pages that say relations are off, the knowledge server's settings and the contracts page; add the log entry (AC-8)
  - files: oms-knowledge-base/semantic-layer/knowledge-graph.md, semantic-suggestions.md, tools/knowledge-server.md, capabilities/knowledge-services.md, FR-045, delivery/ai-augmented-development.md, architecture/context/oms-contracts.md, log.md
  - verify: `cd tools/okf-check && node --test --test-name-pattern "relation and review rules are documented|semantic suggestions" test/kb-content.test.mjs` passes
- [x] **T-7** Read the finished knowledge base with the knowledge server's own code (AC-7)
  - files: none; output kept for verification.md
  - verify: a separate kb-server container logs more than 213 relations and 0 unresolved, and `getRelatedKnowledge` leads from Order Cancellation to the order lifecycle, and from there to a Decision
- [x] **T-8** Run the retrieval evaluation and all knowledge base checks; confirm that no `verified` entry was added (AC-6, AC-9)
  - files: none
  - verify: RetrievalEvalTest passes with recall@5 at least 0.90 and MRR at least 0.80; the five verify commands of the module exit 0; `git diff` adds no `verified` key to the front matter of a page
- [x] **T-9** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
