# Tasks — SPEC-0186: Evaluate everyday-word queries and document search exclude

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

- [x] **T-1** Write the check script and see it fail (AC-1, AC-4, AC-5, AC-6)
  - files: specs/changes/SPEC-0186-evaluate-everyday-word-queries-and-docum/check.py
  - verify: `python3 check.py golden pages live` in the ticket folder fails for each missing part, not with a script error
- [x] **T-2** Add the everyday queries to the golden file (AC-1, AC-2)
  - files: tools/retrieval-evals/oms-golden-queries.yaml
  - verify: `python3 check.py golden` passes and `RetrievalEvalTest` passes with this file and reports both sets
- [x] **T-3** Describe leaving folders out and measuring search quality on the Knowledge Server page (AC-4)
  - files: oms-knowledge-base/tools/knowledge-server.md
  - verify: `python3 check.py knowledge-server` passes
- [x] **T-4** Update the suggestions with the figures and the done and rejected items (AC-6)
  - files: oms-knowledge-base/semantic-layer/semantic-suggestions.md
  - verify: `python3 check.py suggestions` passes
- [x] **T-5** Update the smaller pages and the log (AC-7)
  - files: oms-knowledge-base/semantic-layer/schema-and-constraints.md, oms-knowledge-base/capabilities/non-functional-requirements/NFR-009-knowledge-retrieval-quality.md, oms-knowledge-base/okf-conventions.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` report no error
- [x] **T-6** Measure with embeddings (AC-2, AC-3)
  - files: none
  - verify: `RetrievalEvalTest` with `-Pkb.eval.embeddings=openrouter -Pkb.eval.search-exclude=storyboards` reports hybrid recall@5 of at least 1.000 (golden) and 0.700 (everyday)
- [x] **T-7** Restart kb-server and search for the new section (AC-5)
  - files: none
  - verify: `python3 check.py live` passes
- [x] **T-8** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- `check.py pages` stands for `knowledge-server` and `suggestions` together.
