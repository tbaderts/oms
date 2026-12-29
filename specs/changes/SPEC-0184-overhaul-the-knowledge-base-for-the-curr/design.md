# Design — SPEC-0184: Overhaul the knowledge base for the current architecture

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

`oms-knowledge-base/` has 215 concepts in nine sections. Three tools check it: `tools/okf-check/okf-check.mjs`
(bundle rules), `tools/okf-check/test/kb-coverage.test.mjs` (coverage against the code) and
`tools/okf-check/check-kb-refs.mjs` (references from the rest of the repository). None of them compares the
text of a page with the code.

Seven read-only audits compared every section with the code at 3395ec9. They give a verdict per section of a
page, fact sheets per topic with file paths, and the inbound links of every page that goes. The writers work
from them, and check each fact against the code again before writing it.

Closest example: SPEC-0117 (documentation overhaul), which also began with the checker and its tests.

What constrains the change:
- `kb-coverage.test.mjs` demands the November review register and every page that it lists, so it blocks any
  deletion. `retiredNames()` in `check-kb-refs.mjs` reads the same register.
- `RelayThroughputRecordTest` in oms-core, and `oms-core/build.gradle`, read JSON files in `architecture/assessments/`.
- `OrderLifecyclePageTest` reads sections 3 and 6 of `domain/concepts/order-lifecycle.md`.
- `AlertRulesProvisioningTest` reads `infrastructure/observability.md` and its anchors.
- `specs/config.json` and tests in `specs/tools` name the debt register, `ci-cd.md`, `spec-driven-development.md` and
  `reviewer-eval.md`. These paths stay.
- P-13 and Javadoc cite `framework/validation-engine.md` and `exception-handling.md`. These paths stay.
- Applied changelogs 014 and 031 cite `state-store.md` or `projections.md`. The changelogs are never edited (P-07),
  so both pages stay.

## Approach

**1. Checks first.** The register test goes and new tests come, red at first:

| Test | Where | Checks |
|---|---|---|
| no review documents | `kb-content.test.mjs` (new) | no `Assessment` in the vocabulary or as a type, no `assessments/` folder, no file named as a review or assessment |
| topics | `kb-content.test.mjs` | the 13 topics of AC-2 each map to one existing page that its folder's index links |
| names exist | `kb-content.test.mjs` | every type that a Java sample declares, and every compound class name in a code span, occurs in the source code. Planned pages (Capability `planned`, Requirement `not-implemented`, Concept Paper) are exempt, and so are pages about code in the sibling repositories, by an explicit list |
| debt register | `kb-content.test.mjs` | each row has a severity, a place that resolves in the repository, an impact and a fix; no section about resolved debt |
| features | `kb-coverage.test.mjs` | every OpenAPI path, RSocket route, scheduled job and UI tab is in a capability's `features` list; every listed item exists; exemptions carry a reason |
| suggestions | `kb-content.test.mjs` | the semantic layer page has its ranked table with the four required columns filled |

`features` is a new key of a Capability, for example
`features: ["openapi:/orders/{orderId}/tree", "rsocket:orders.stream", "job:RetentionJob", "screen:outbox"]`. It is
documented in the conventions. `check-kb-refs.mjs` takes retired names from the `aliases` in the bundle
instead of from the register.

**2. Rescue facts, then delete.** Each fact that the audits mark for a live page is written there before its source
goes. A deleted page's id becomes an `alias` of the page that replaces it, if there is one, so old links still
resolve on the knowledge server.

**3. Write in parallel.** Each writer owns a set of files and edits nothing else. Shared files (folder and
root indexes, `log.md`, golden queries, tests) belong to the coordinator.

| Writer | Owns |
|---|---|
| Framework | `framework/**`, `architecture/concepts/{state-store,projections}.md`, `domain/model/{order-event,command-log,order-execution-projection}.md`, `domain/interfaces/{command,query,rest-read}-api.md` |
| Messaging | `architecture/concepts/{idempotence,event-sourcing}.md`, `architecture/patterns/**`, `domain/interfaces/{message,market-data}-api.md`, `domain/model/outbox-message.md` |
| Domain | `domain/concepts/**`, the other `domain/model/**` pages |
| Catalogue, functional | the capabilities, use cases, actors and FRs |
| Catalogue, non-functional | the NFRs |
| Architecture | `architecture/{context,decisions,technical-debt}/**`, `retention-and-archive.md`, `performance-measurements.md`, `infrastructure/**` |
| Delivery and UI | `delivery/**`, `ui/**`, `tools/**`, `semantic-layer/**`, `okf-conventions.md` |

**4. Loop until dry.** Fresh reviewers, who did not write the pages, compare each section with the code and
report wrong statements, missing topics and duplicates. Confirmed findings are fixed and that section is
reviewed again. The loop ends when a round finds no wrong statement. `reviewed_since` moves to this review,
so the checker fails for any page that nobody has reviewed and stamped.

**New pages:** `architecture/concepts/idempotence.md`, `architecture/concepts/event-sourcing.md`,
`architecture/performance-measurements.md`, `domain/concepts/order-tree.md`,
`domain/concepts/planned-allocation-and-booking.md` (the roadmap page), `framework/core-architecture.md`,
`framework/cqrs.md`, `framework/event-log.md`, `semantic-layer/semantic-suggestions.md`; capabilities
`access-control`, `failure-recovery`, `client-order-working`, `market-and-reference-data`,
`retention-and-archive`, `monitoring-and-alerting`, `load-testing`, `market-connectivity`; FR-060 to FR-102;
NFR-012 to NFR-031; UC-023 to UC-030.

**One topic, one page.** Where topics touch, one page owns the fact and the others link to it:

| Topic | Owner | Others say only |
|---|---|---|
| State transitions of an order | `order-lifecycle.md` (a test compares it with the code) | `state-machine.md`: the mechanism, and which machine applies |
| Lock order and transaction limits | `transaction-handling.md` | `order-tree.md`: that the root is locked first |
| Event sourcing | `event-sourcing.md`: principles, aggregate, replay, schema versions | `event-log.md`: table, append, partitions; `order-event.md`: fields |
| Topics and message fields | `message-api.md` | `kafka-messaging.md`: clients, retry, dead letters |
| REST contract | `command-api.md`, `query-api.md` | `cqrs.md`: the split and its consistency |

## Contract Changes

None — no API or message changes.

## Data & Persistence

None — no schema or data changes. Applied changelogs are not touched.

## Events & Messaging

None — the pages describe them, the code does not change.

## Domain, State & Orchestration

None — no behaviour changes. In oms-core only these change:
- Javadoc in `OrderMapper`, `OrderRepository`, `OrderQueryService`, `OrderSpecifications`, `ParentEffects` and `BaselineSummary`
  that names a deleted page, and comments that the audits found wrong (`OrderEventAppender` on roots,
  `LifecycleAction` on client cancels, `CommandRegistry` on the status code, `ProjectionRebuilder`, `ProjectionsEndpoint`);
- the relay reports move to `oms-core/src/test/resources/relay-throughput-2026-12/`, with the path in
  `RelayThroughputRecordTest` and the input line in `build.gradle`.

## Alternatives & Decisions

- **Rewrite the framework pages from the code** — alternative: correct them line by line. Rejected: up to 90% of
  their text is invented, and a correction keeps its structure.
- **Keep the paths of rewritten pages** — alternative: better file names. Rejected: a policy, Javadoc and other
  pages cite them.
- **Check names against all source text** — alternative: a list of allowed framework classes. Rejected: such a
  list needs upkeep. A class that the code uses occurs in the code, a framework class included.
- **`features` on capabilities** — alternative: a mapping inside the test. Rejected: the mapping is knowledge
  that readers and agents can use.
- **One page of measurements** — alternative: keep the dated reports. Rejected: the goal removes them, and only
  the current figures are used. SPEC-0144 gets a note on where its result goes.
- **"Builds alone" and "keeps to the architecture" are not requirements** — policies P-01 to P-19 state them.
  The audit's NFR-031 to NFR-033 become NFR-029 to NFR-031.
- **NFR-006 becomes implemented** — it asks only that latency is measured. The missing target stays a known gap.
- **No new dependency.**

## Risks & Mitigations

- **A rewritten page is wrong again.** Writers verify against the code and cite files; `sources` lets
  `OMS-DRIFT` flag the page later; other agents review it.
- **A deleted page held a fact that nobody kept.** The audits list these facts with their destination, a reviewer
  checks that list, and git keeps the pages.
- **A requirement is marked implemented without proof.** The audit judged coverage mostly by test names, so the
  writer opens each cited test first and otherwise marks the requirement partial.
- **Search gets worse.** The retrieval evaluation runs before and after. Golden answers change only where the
  page moved or another page is the better answer; no query is removed to pass.
- **Another session works in this checkout.** Only files of this ticket are staged.

## Test Strategy

The node tests run in `spec verify` of the module oms-knowledge-base.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (node) | kb-content.test.mjs#no review or assessment documents | none in the bundle, type not in the vocabulary; a fixture with one fails |
| AC-2 | unit (node) | kb-content.test.mjs#every required topic has one page | 13 topics, page exists, its index links it |
| AC-3 | unit (node) | kb-content.test.mjs#pages name only classes that exist | samples and code spans; a fixture with an invented class fails |
| AC-4 | unit (node) | kb-content.test.mjs#debt register holds only open debt | columns filled, places resolve, no resolved section |
| AC-5 | unit (node) | kb-coverage.test.mjs#every feature belongs to a capability | paths, routes, jobs, tabs; plus the existing command test |
| AC-6 | unit (node) | okf-check.mjs rules OMS-CAP, OMS-REQ, OMS-TRACE, OMS-PROV (existing tests in okf-check.test.mjs) | requirement, use case, code and test for each |
| AC-7 | unit (node) | kb-content.test.mjs#semantic suggestions are complete | ranked rows with change, server feature, server change, check |
| AC-8 | tool run | okf-check, check-kb-refs, docs-check, and RelayThroughputRecordTest and OrderLifecyclePageTest in oms-core | exit 0 and green |
| AC-9 | tool run | RetrievalEvalTest of kb-server, on a scratch copy with this knowledge base | recall@5 ≥ 0.90 and MRR ≥ 0.80, keyword search |

AC-9 cannot run in this repository's CI, because the test lives in the knowledge-server repository. Its output
is recorded in verification.md.

## Policy Compliance

<!-- For every policy in specs/policies/architecture-policies.md: Status is `comply`, `n/a` or
     `exception`. For comply, say *how* briefly. n/a and exception need a justification. Any
     exception forces human approval of this design. -->

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No contract or generated model changes |
| P-03 | Never edit generated code | n/a | Generated code is not touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No state changes |
| P-06 | Kafka only through the transactional outbox | n/a | No messages change |
| P-07 | Schema changes through new Liquibase changesets | comply | No changeset is edited; pages that applied changelogs cite keep their path |
| P-08 | Concurrency and idempotency are explicit | n/a | No behaviour changes |
| P-09 | Commands and queries stay separate | n/a | No behaviour changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No behaviour changes |
| P-11 | Layering and conventions | comply | Only comments, one test path and one build input change in oms-core |
| P-12 | Jackson 3 only | n/a | No Java code with JSON changes |
| P-13 | Errors and validation follow the framework specs | comply | The two framework pages keep their path and are rewritten to match the code |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | New node tests are written first and are red before the pages change; AC-9 runs in the sibling repository |
| P-15 | Observability | n/a | No runtime code changes |
| P-16 | Security | comply | Pages hold no secrets; the access control page names development defaults only by variable name |
| P-17 | Simplicity and dependencies | comply | No new dependency; one new test file next to the existing ones |
| P-18 | Modules build standalone | comply | The relay reports move into oms-core, so its tests depend less on the knowledge base |
| P-19 | Documentation follows behaviour | comply | This ticket is the documentation change |

## Knowledge Base Updates

Every page under `oms-knowledge-base/` is reviewed. The proposal lists the pages that go, *Approach* the new ones and
the rewrites. `log.md` gets one entry, and its links to deleted pages become plain text.
