# Tasks — SPEC-0117: Overhaul OMS documentation and remove legacy content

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

### Checker (test-first)

- [x] **T-1** Scaffold `tools/docs-check` (package.json with js-yaml, README, config, CLI with exit codes 0/1/2 and `--root`) and a failing exit-code test (AC-4)
  - files: tools/docs-check/package.json, tools/docs-check/README.md, tools/docs-check/docs-check.config.json, tools/docs-check/docs-check.mjs, tools/docs-check/test/docs-check.test.mjs, tools/docs-check/test/fixtures/valid/**
  - verify: `node --test tools/docs-check/test/docs-check.test.mjs` passes `#exit code is 1 on findings and 0 when clean` (red before the CLI exists)
- [x] **T-2** Write failing `#broken links are reported with file and rule`, then implement `LINKS` (AC-4)
  - files: tools/docs-check/docs-check.mjs, tools/docs-check/test/docs-check.test.mjs, tools/docs-check/test/fixtures/broken-link/**
  - verify: `node --test tools/docs-check/test/docs-check.test.mjs` passes
- [x] **T-3** Write failing `#root README: sections, module links and two SVGs`, then implement `SECTIONS`, `MODULE-LINKS` and `SVG-COUNT` (AC-1)
  - files: tools/docs-check/docs-check.mjs, tools/docs-check/test/docs-check.test.mjs, tools/docs-check/test/fixtures/**
  - verify: `node --test tools/docs-check/test/docs-check.test.mjs` passes
- [x] **T-4** Write failing `#svg rules` with the seven SVG fixtures, then implement `SVG-RULES` (well-formedness tokenizer, viewBox, script/foreignObject/href/image, background or dark media) (AC-3)
  - files: tools/docs-check/docs-check.mjs, tools/docs-check/test/docs-check.test.mjs, tools/docs-check/test/fixtures/svg/**
  - verify: `node --test tools/docs-check/test/docs-check.test.mjs` passes
- [x] **T-5** Write failing `#service README needs sections, an SVG and the configured port` and `#library README needs purpose and usage`, then implement the service and library rules and `PORT` (AC-2)
  - files: tools/docs-check/docs-check.mjs, tools/docs-check/test/docs-check.test.mjs, tools/docs-check/test/fixtures/**
  - verify: `node --test tools/docs-check/test/docs-check.test.mjs` passes
- [x] **T-6** Write failing `#retired terms in live docs, not in excluded or point-in-time docs`, then implement `RETIRED` (AC-6)
  - files: tools/docs-check/docs-check.mjs, tools/docs-check/test/docs-check.test.mjs, tools/docs-check/test/fixtures/**
  - verify: `node --test tools/docs-check/test/docs-check.test.mjs` passes
- [x] **T-7** Write failing `#kb coverage needs a concept with repo source linked from its index`, then implement `KB-COVERAGE` (AC-8)
  - files: tools/docs-check/docs-check.mjs, tools/docs-check/test/docs-check.test.mjs, tools/docs-check/test/fixtures/**
  - verify: `node --test tools/docs-check/test/docs-check.test.mjs` passes
- [x] **T-8** Write `repo.test.mjs` (real tree passes docs-check; legacy gone and mission-control docs moved; KB has no errors, deprecated docs or archive; CI runs docs-check). It stays red until T-25 (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: tools/docs-check/test/repo.test.mjs
  - verify: `node --test tools/docs-check/test/repo.test.mjs` runs and its failures name only the expected findings (recorded in Notes)
- [x] **T-9** Add the `docs` entry to the `node` matrix in `.github/workflows/build.yml` (AC-9)
  - files: .github/workflows/build.yml
  - verify: `node --test --test-name-pattern "CI runs docs-check" tools/docs-check/test/repo.test.mjs` passes

### Knowledge base

- [x] **T-10** Update the okf-check messages for `OMS-DEPRECATED` ("delete it") and `OMS-STALE`, with their tests and README (AC-7)
  - files: tools/okf-check/okf-check.mjs, tools/okf-check/test/okf-check.test.mjs, tools/okf-check/README.md
  - verify: `cd tools/okf-check && npm test` passes
- [x] **T-11** Delete `archive/` and FR-034. Fix the inbound links in the 9 live pages and the indexes, and rewrite the archive rule in okf-conventions.md, knowledge-base-strategy.md and ai-augmented-development.md (AC-7)
  - files: oms-knowledge-base/archive/**, oms-knowledge-base/capabilities/functional-requirements/**, oms-knowledge-base/index.md, oms-knowledge-base/okf-conventions.md, oms-knowledge-base/semantic-layer/knowledge-base-strategy.md, the 9 pages named in design.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors and no `OMS-DEPRECATED`, and `archive/` does not exist
- [x] **T-12** Delete `animations/` and its `.gitignore` entry (AC-7)
  - files: oms-knowledge-base/animations/*.py, .gitignore
  - verify: `git ls-files oms-knowledge-base/animations` is empty, and okf-check reports 0 errors
- [x] **T-13** Resolve drift in `domain/` and `framework/`: review each source diff, then correct or re-stamp `updated` (AC-7)
  - files: oms-knowledge-base/domain/**, oms-knowledge-base/framework/**
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base | grep OMS-DRIFT | grep -E " (domain|framework)/"` is empty; per-document outcomes recorded in Notes
- [x] **T-14** Resolve drift in `capabilities/` (AC-7)
  - files: oms-knowledge-base/capabilities/**
  - verify: the okf-check drift grep for ` capabilities/` is empty; outcomes recorded in Notes
- [x] **T-15** Resolve drift in `architecture/` (AC-7)
  - files: oms-knowledge-base/architecture/**
  - verify: the okf-check drift grep for ` architecture/` is empty; outcomes recorded in Notes
- [x] **T-16** Resolve drift in `infrastructure/`, `ui/`, `tools/`, `delivery/` and `semantic-layer/` (AC-7)
  - files: oms-knowledge-base/{infrastructure,ui,tools,delivery,semantic-layer}/**
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base --json` reports 0 errors and no `OMS-DRIFT` warnings
- [x] **T-17** Fold the secondary module documents into the knowledge base (filtered streaming, execution pipeline, open findings of ANALYSIS.md and ARCHITECTURE-REVIEW.md into technical debt), then delete those files and `ARCHITECTURE-REVIEW.md` (AC-5, AC-6)
  - files: oms-knowledge-base/capabilities/real-time-streaming.md, oms-knowledge-base/capabilities/execution-processing.md, oms-knowledge-base/framework/task-orchestrator.md, oms-knowledge-base/architecture/technical-debt/**, oms-streaming-service/ANALYSIS.md, oms-streaming-service/docs/FILTERED_STREAMING.md, oms-core/src/main/java/org/example/oms/service/execution/README.md, ARCHITECTURE-REVIEW.md
  - verify: the files are gone, and okf-check reports 0 errors
- [x] **T-18** Fill the KB-COVERAGE gaps with new concept pages, linked from their index (AC-8)
  - files: oms-knowledge-base/capabilities/** or architecture/context/**
  - verify: `node tools/docs-check/docs-check.mjs` reports no `KB-COVERAGE` finding, and okf-check reports 0 errors

### Legacy and repository documents

- [x] **T-19** Move the mission-control design and plan to `mission-control/docs/`, link them from its README and `tools/mission-control.md`, and delete `docs/` (AC-5)
  - files: mission-control/docs/design.md, mission-control/docs/implementation-plan.md, mission-control/README.md, oms-knowledge-base/tools/mission-control.md, docs/**
  - verify: `node --test --test-name-pattern "legacy locations" tools/docs-check/test/repo.test.mjs` passes
- [x] **T-20** Clean `.github/` (delete the chatmode; correct oms.agent.md and copilot-instructions.md), CLAUDE.md, AGENTS.md and specs/project.md (AC-4, AC-6)
  - files: .github/chatmodes/Oms.chatmode.md, .github/agents/oms.agent.md, .github/copilot-instructions.md, CLAUDE.md, AGENTS.md, specs/project.md
  - verify: `node tools/docs-check/docs-check.mjs` reports no `RETIRED` or `LINKS` finding in these files

### READMEs and diagrams

- [x] **T-21** Draw `.github/readme/{oms-banner,oms-architecture,order-flow}.svg` in the house style (AC-1, AC-3)
  - files: .github/readme/*.svg
  - verify: `node tools/docs-check/docs-check.mjs` reports no `SVG-RULES` for them (via T-22); each opens in a browser without errors
- [x] **T-22** Rewrite the root `README.md` (AC-1, AC-4)
  - files: README.md
  - verify: `node tools/docs-check/docs-check.mjs` reports no finding for README.md
- [x] **T-23** oms-core: architecture and command-pipeline SVGs, and the README rewritten to the outline (AC-2, AC-3)
  - files: oms-core/docs/images/*.svg, oms-core/README.md
  - verify: `node tools/docs-check/docs-check.mjs` reports no finding for oms-core/README.md
- [x] **T-24** oms-streaming-service, oms-exchange-simulator and oms-price-service: SVG and README each (AC-2, AC-3)
  - files: oms-streaming-service/docs/images/*.svg, oms-streaming-service/README.md, oms-exchange-simulator/docs/images/*.svg, oms-exchange-simulator/README.md, oms-price-service/docs/images/*.svg, oms-price-service/README.md
  - verify: `node tools/docs-check/docs-check.mjs` reports no finding for these READMEs
- [x] **T-25** oms-ui: SVG and README (folding in oms-ui/docs, then deleting it). oms-contracts README refresh, and the new oms-kafka-errors README (AC-2, AC-3, AC-5)
  - files: oms-ui/docs/**, oms-ui/README.md, oms-ui/docs/images/*.svg, oms-contracts/README.md, oms-kafka-errors/README.md
  - verify: `node tools/docs-check/docs-check.mjs` exits 0, and `node --test tools/docs-check/test/` passes

### Close

- [x] **T-26** Add a SPEC-0117 entry to the knowledge-base `log.md` (AC-7)
  - files: oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors
- [x] **T-27** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - verify: `node specs/tools/spec.mjs verify SPEC-0117` exits 0

## Notes

- The drift tasks (T-13–T-16) record each document as `corrected: <what>` or `reviewed, no change`
  under the heading "Drift review" below, as evidence for AC-7.
- The repo test (T-8) is red until the last README task (T-25). The findings it reports are recorded
  here after T-8.

### Implementation notes

- **Module READMEs (T-23–T-25).** Each README was checked against its code, not only against its old
  text. Corrections that came out of that:
  - oms-streaming-service: the topic names (`oms_orders`/`oms_executions`, not `orders`) and the
    WebSocket path (`/trade-blotter/stream`, the path oms-ui uses). The documented "mock mode" no
    longer exists. With `KAFKA_ENABLED=false` there is no `EventStreamProvider` bean, so the
    README says Kafka is required. Whether to restore a mock is a follow-up, not doc work.
  - oms-contracts: 38 Avro schemas, not 30, and the consumer table now lists every module.
  - oms-core: `readme.txt` held Kubernetes, skaffold and dead variables (`TRACING_URL`,
    `DEAD_LETTER_TOPIC`, `TX_ID_PREFIX`). Only the variables `application.yml` still reads were
    kept.
- **Checker fixtures (T-1–T-7).** The tests copy one `valid` fixture tree and apply edits per case
  (okf-check's pattern), instead of a folder per bad case. The SVG cases are inline strings.
- **okf-check tests (T-10).** Three `kb-coverage.test.mjs` tests were already failing before this
  ticket. Two went green when the test learned that commands are registered in
  `CommandRegistrations` since SPEC-0106/0098.
  - The third flagged `Account`, `AccountLimit` and `Instrument` as undocumented entities.
    `reference-data.md` documents all three. It now declares `AccountLimit` and its sources, and the
    test accepts a comma-separated `entity` list.
  - The review-register test skips rows whose target SPEC-0117 deleted (the archive and FR-034).
- **`.gitignore` (T-12).** The `oms-knowledge-base/animations/media/` entry stays, with a new
  comment. The 156 MB of local renders would otherwise show up as untracked files until the
  maintainer deletes them.
- **FILTERED_STREAMING.md (T-17).** It is folded into the oms-streaming-service README in T-24, not
  into the knowledge base: filter syntax and `rsc` examples are module usage.
  `capabilities/real-time-streaming.md` and FR-025 already cover the behaviour.
- **`oms-core/src/main/resources/readme.txt`.** It is an outdated cheat sheet with the Jaeger
  migration note and default credentials. It is folded into the oms-core README in T-23 and deleted.
- **Technical debt.**
  - TD-7 is resolved (SPEC-0052), TD-8 is resolved (RSocket route tests exist), and TD-11 left with
    the knowledge server.
  - The open leftovers of the August 2026 review (`useSpringBoot3`, test files in `src/main`,
    `$buildDir`) are recorded as TD-17. They are code changes, out of scope here.
- **Retired terms.** "Qdrant" was taken off the list: it is legitimately an operator in the
  Cozystack catalogue and part of the knowledge server's history, not a retired OMS term.

### Drift review (T-13–T-16)

There were 264 `OMS-DRIFT` warnings on 91 documents. 48 of the documents were last reviewed on
2026-11-15; the 30 source commits since then were grouped and checked as follows:

1. **Identifiers.** Every backticked CamelCase identifier in live pages was checked against the code.
   - The pages flagged mention design sketches, FIX tags, or code in the knowledge-server and cockpit
     repositories. Each page already says so.
   - One real hit: `specs/project.md` names `OrderAcceptCommandProcessor` as the closest example, but
     it was removed (fixed in T-20).
2. **Removed identifiers per document.** For each drifted page, I listed the identifiers its sources'
   diffs since its `updated` removed, and searched for them in the page. There were no hits.
3. **Superseded claims.** I grepped for statements that later tickets made false (no
   authentication, no entitlements, no limits, no calendar, no redrive, and so on). Corrected:
   - `architecture/concepts/projections.md`: the management endpoints need the OPS role
     (SPEC-0098).
   - `delivery/ai-augmented-development.md`: "Java 21+" is now Java 25.
4. **Commits without a ticket.**
   - These were reviewed against their diffs: 1368243 expire time, 8738b3f order notices,
     a703700 security, 10d8dc4 retention, c287ae9 price service and 7a89621 order entry.
   - The expiry, retention, security and price pages already describe them.
5. **Enumerations against the code.**
   - Task pipelines (`TaskPipeline.of`) were compared with every arrow sequence in the pages.
     Corrected:
     - `capabilities/execution-processing.md` was missing `CheckExpectedVersionTask` and
       `RippleToParentTask`;
     - `capabilities/order-cancellation.md` was missing `CheckExpectedVersionTask`.
   - `oms.*` properties, metric names, topics and error URNs: no stale entries.
   - `/api` paths: `ui/admin-ui.md` listed a `/api/v1/queries` service that does not exist.
     Corrected to `/api/query/search`, `/api/query/executions/search` and
     `/api/command/execute`.

Outcome: 6 pages corrected, as listed above, plus the archive-link and chat-mode edits. The other
85 drifted pages were reviewed through checks 1–5 with no change needed, and re-stamped
`updated: "2026-12-11T12:00:00Z"`. okf-check now reports 0 errors and 0 warnings.

**Correction after the independent review.** The reviewer found stale facts on pages this review had
re-stamped as "no change needed", so the claim above was too strong:
- **What check 5 missed.** It compared topic names against the configured topics, but not the
  dead-letter naming, which SPEC-0077 changed to `<topic>.<service>.DLT`.
- **Pages that still said `commands.DLT` or `<topic>.DLT`, now corrected:**
  - `domain/interfaces/message-api.md`;
  - `capabilities/non-functional-requirements/NFR-005-dead-letter-failed-commands.md`;
  - `framework/exception-handling.md`;
  - `domain/model/glossary.md`;
  - `architecture/concepts/target-architecture.md`.
- **A second pass over every live page,** this time looking for facts the module READMEs had also
  got wrong:
  - generated API interfaces: `contract-first-codegen.md` listed 4 of oms-core's 6 interfaces and
    said only oms-core generates any;
  - execId formats: `exchange-simulator.md` and `ui/admin-ui.md` still described
    `<orderId>-F<n>`, which SPEC-0087 replaced with ULIDs;
  - every backticked class name, against all module sources and the knowledge-server repository:
    `capabilities/knowledge-services.md` named `OrderSearchMcpToolsTest` and
    `KbExplorerControllerTest`, which no longer exist;
  - every `/api/...` path, against the OpenAPI specs and the controller mappings: no other stale
    path. The remaining hits are draft specifications, or documents that mark them as history or
    target design.

All of these pages are corrected. The 85 "no change" pages were reviewed by the mechanical checks
above, not each re-read in full.
