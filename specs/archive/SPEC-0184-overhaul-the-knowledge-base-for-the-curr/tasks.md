# Tasks — SPEC-0184: Overhaul the knowledge base for the current architecture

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
> - [x] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.omslab.core…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

### Checks first

- [x] **T-1** Write `kb-content.test.mjs` with the tests on reviews, topics, class names, the debt register and the suggestions; each fails on the present pages (AC-1, AC-2, AC-3, AC-4, AC-7)
  - files: tools/okf-check/test/kb-content.test.mjs
  - verify: `node --test tools/okf-check/test/kb-content.test.mjs` runs, and each test fails for the expected pages (recorded under Notes)
- [x] **T-2** Replace the review register test by `every feature belongs to a capability`, and take retired names from `aliases` (AC-5, AC-8)
  - files: tools/okf-check/test/kb-coverage.test.mjs, tools/okf-check/check-kb-refs.mjs, tools/okf-check/test/check-kb-refs.test.mjs
  - verify: `node --test tools/okf-check/test/check-kb-refs.test.mjs` passes, and the feature test fails only for missing `features`
- [x] **T-3** Move the relay reports to the oms-core test resources (AC-8)
  - files: oms-core/src/test/resources/relay-throughput-2026-12/**, oms-core/build.gradle, oms-core/src/test/java/org/omslab/core/load/RelayThroughputRecordTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.load.RelayThroughputRecordTest'` passes

### Pages, written in parallel (one owner per file)

- [x] **T-4** Framework: core architecture, CQRS and event log pages; state machine, validation, task orchestrator and error handling rewritten; state store, projections and API pages corrected (AC-2, AC-3)
  - files: oms-knowledge-base/framework/**, architecture/concepts/{state-store,projections}.md, domain/interfaces/{command,query,rest-read}-api.md, domain/model/{order-event,command-log,order-execution-projection}.md
  - verify: the test `pages name only classes that exist` lists none of these files
- [x] **T-5** Messaging: idempotence and event sourcing pages; transactions and locking, and Kafka extended; message API corrected (AC-2, AC-3)
  - files: oms-knowledge-base/architecture/concepts/{idempotence,event-sourcing}.md, architecture/patterns/**, domain/interfaces/{message,market-data}-api.md, domain/model/outbox-message.md
  - verify: the test `pages name only classes that exist` lists none of these files
- [x] **T-6** Domain: order tree and roadmap pages; lifecycle and execution reporting rewritten; model pages corrected (AC-2, AC-3)
  - files: oms-knowledge-base/domain/concepts/**, domain/model/**
  - verify: `cd oms-core && ./gradlew test --tests '*OrderLifecyclePageTest'` passes, and the test `pages name only classes that exist` lists none of these files
- [x] **T-7** Catalogue: 8 capabilities, FR-060 to FR-102, UC-023 to UC-030, `features` lists, corrections (AC-5, AC-6)
  - files: oms-knowledge-base/capabilities/** without the NFRs
  - verify: the tests `every feature belongs to a capability` and `every command schema belongs to exactly one capability` pass
- [x] **T-8** Catalogue: NFR-012 to NFR-031 and corrections of NFR-001 to NFR-011 (AC-6)
  - files: oms-knowledge-base/capabilities/non-functional-requirements/**
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no error for these files
- [x] **T-9** Architecture: debt register, C4 model, components, decisions, performance measurements, infrastructure (AC-3, AC-4)
  - files: oms-knowledge-base/architecture/{context,decisions,technical-debt}/**, architecture/performance-measurements.md, architecture/concepts/retention-and-archive.md, infrastructure/**
  - verify: the test `debt register holds only open debt` passes, and the test `pages name only classes that exist` lists none of these files
- [x] **T-10** Delivery, UI, tools and semantic layer: testing and admin UI pages rewritten, suggestions page, conventions (AC-3, AC-7)
  - files: oms-knowledge-base/{delivery,ui,tools,semantic-layer}/**, okf-conventions.md
  - verify: the test `semantic suggestions are complete` passes, and the test `pages name only classes that exist` lists none of these files

### Joining

- [x] **T-11** Delete the pages that the proposal lists; repair indexes, aliases, log, references in Java, READMEs, tools and SPEC-0144 (AC-1, AC-2, AC-8)
  - files: oms-knowledge-base/**, oms-core Javadoc, oms-price-service/README.md, oms-streaming-service/README.md, tools/docs-check/**, specs/changes/SPEC-0144-*/**
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs` and `node tools/docs-check/docs-check.mjs` exit 0, and `npm --prefix tools/okf-check test` passes
- [x] **T-12** Update the golden queries and reach the search target (AC-9)
  - files: tools/retrieval-evals/oms-golden-queries.yaml
  - verify: kb-server `RetrievalEvalTest` passes on a scratch copy with recall@5 ≥ 0.90 and MRR ≥ 0.80
- [x] **T-13** Review every section against the code with fresh reviewers, fix what is confirmed, and repeat until a round finds no wrong statement; move `reviewed_since` (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7)
  - files: oms-knowledge-base/**
  - verify: the last round reports no wrong statement (rounds and counts under Notes), and okf-check passes with the new `reviewed_since`
- [x] **T-14** Run the policy check (AC-8)
  - files: (none)
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-4 to T-10 run in parallel; each is ticked when its own check passes.
- T-1, first run: 5 red (reviews; topics; class names on 13 pages; the debt register for its resolved
  sections; no suggestions page) and 3 green (the fixture tests).
- The ticket covers oms-streaming-service too, because its README links to a page that goes.
- T-13 starts while T-7 still runs: the finished sections are reviewed first, the capabilities when
  they are written. T-11 and T-12 are ticked after T-7, because their checks need all pages.
- T-12: the first run on the new pages gave recall@5 0.962 and MRR 0.727. Vague headings ("Replay",
  "Tools", "Lock order") were replaced by descriptive ones on 14 pages, because the server weighs headings
  double; that gave 1.000 and 0.869. The headings were chosen with the golden queries at hand, so the
  figure flatters the search for other questions. `domain/model/order.md` was added as an answer to the
  MapStruct query, because the section on the mappers is there now.
- T-7, T-8 and T-11 were checked on a scratch copy of HEAD with only this ticket's files. In the shared
  checkout two coverage tests fail on the uncommitted endpoint and job of SPEC-0182, another session's work.
- T-13, wrong statements found per round, each round by a new reviewer, until a round found none:
  - domain 9, 6, 1, 0; capabilities, use cases and actors 12, 3, 1, 0; FR-001 to FR-059 14, 1, 0;
  - FR-060 to FR-102 and the NFRs 10, 4, 2, 2, 0; framework and APIs 10, 6, 1, 2, 0;
  - messaging and transactions 9, 9, 1, 1, 0; delivery, UI, tools and semantic layer 16, 14, 3, 2, 2, 1, 0;
  - architecture and infrastructure 5, 11, 4, 7, 3, 3 (the last 3 all in `observability.md`);
  - `infrastructure/**` alone in round 7: 4; `observability.md` alone from round 8: 3, 4, 2, 1, 3, then in two halves
    claim by claim 6, 2, 0.
- The claim-by-claim check of `observability.md` found errors that reviews of whole sections had missed, one of them
  repeated on a page that already had a round with 0. So a 0 means that a reviewer found nothing, not that a page
  is free of errors. Everything was read in the code; nothing was tried on a running stack.
- T-12: three golden queries were replaced, because the approved proposal deletes the pages that answered them:
  "test data builder pattern", "team values and engineering principles" and "Order entity fields and sub-domain
  extension". Their replacements ask about the pages that are there now; all three rank first, which raises the MRR.
- More than planned in the design: NFR-032 (a lost instance), NFR-033 (encryption) and the debt entries TD-34 to
  TD-42, all found by the reviews.
