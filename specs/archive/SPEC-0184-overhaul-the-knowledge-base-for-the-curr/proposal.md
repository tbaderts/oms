# Proposal — SPEC-0184: Overhaul the knowledge base for the current architecture

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The knowledge base has 215 concepts and about 38,000 lines. The checker reports 0 errors, but it can
only check structure, not whether a page is true. Seven audits compared the pages with the code:

- **The framework pages describe code that does not exist.** `validation-engine.md` (1,473 lines) is
  almost all invented: 19 of the 22 types that its samples declare are not in the code.
  `exception-handling.md` declares 18 of 23 that are not, and says that a repeated create returns the
  existing order; the code refuses it. `event-streaming.md` (1,032 lines) is mostly fictional too.
- **Reviews sit next to live pages.** `architecture/assessments/` and
  `semantic-layer/kb-review-2026-11.md` hold about 3,800 lines of dated reviews and measurements. They
  describe the system of their day, and search returns them beside the current pages.
- **Some topics have no page of their own.** Idempotence, locking, order tree handling and the Kafka
  retry and dead-letter path are spread over several pages.
- **The technical debt register is part history.** Its open table was last verified as a whole on
  2026-11-14, and more than half of the page describes debt that is already resolved.
- **The catalogue is incomplete.** Access control, recovery from dead letters, working client orders,
  market data, archiving, alerting and load runs are built but have no capability.
- **Search misses its own target.** Mean reciprocal rank on the golden queries is 0.767; NFR-009
  requires 0.80 (keyword search, measured offline on 2026-12-28).

People and AI agents design changes from these pages, so a wrong page leads to wrong changes.

## What Changes

**Deleted.** Facts that a live page still needs move first; git keeps the rest.

| Group | Pages |
|---|---|
| Reviews | `architecture/assessments/`: the convergence assessment (Markdown and PDF) and the reviews of 2026-10-30, 2026-11-07 and 2026-12-16; `semantic-layer/kb-review-2026-11.md` |
| Fictional or superseded | `architecture/concepts/event-streaming.md`, `architecture/concepts/target-architecture.md` (a plan, now delivered), `architecture/illustrations/`, `ui/order-state-indicator.md` (never built) |
| Covered better elsewhere | `domain/concepts/order-quantity-calculations.md`, `domain/concepts/order-replace.md`, `domain/model/domain-model.md` |
| Papers for features never built | `order-grouping`, `block-order-allocation`, `booking-integration`, `post-trade-analytics`, `order-model-trading-capacity` (3,913 lines), condensed into one roadmap page. Their planned capabilities and requirements stay |
| Generic team documents | `delivery/manifesto.md`, `delivery/skill-profiles.md`, `delivery/software-architecture-methodology.md` |
| Merged | `context/system-context.md` into `c4-model.md`; `delivery/release-and-deploy.md` into `ci-cd.md`; `infrastructure/cozystack.md` into ADR-006 |

**Measurements are not reviews.** The load baselines and the create-path profile become one page with the
current figures. The provider comparison goes into the price service page. The relay figures go into the
outbox page, and their JSON files move to oms-core's test resources, because an oms-core test reads them.

**The topics of the goal**

| Topic | Page |
|---|---|
| Idempotence | new `architecture/concepts/idempotence.md` |
| Transactions and locking | `architecture/patterns/transaction-handling.md`, extended (lock order, isolation, work after commit) |
| Event sourcing principles, aggregates | new `architecture/concepts/event-sourcing.md` |
| Order tree handling | new `domain/concepts/order-tree.md` |
| Kafka setup, retry and error handling, dead-letter topics; messaging | `architecture/patterns/kafka-messaging.md`, corrected and extended |
| Core architecture | new `framework/core-architecture.md` |
| CQRS | new `framework/cqrs.md` |
| Command and query API | `domain/interfaces/command-api.md` and `query-api.md`, corrected |
| State machine | `framework/state-machine.md`, rewritten |
| Validations | `framework/validation-engine.md`, rewritten |
| Task orchestrator, pipelines | `framework/task-orchestrator.md`, rewritten |
| Event log | new `framework/event-log.md` |

**Also rewritten, shorter:** `framework/exception-handling.md`, `order-lifecycle.md`,
`execution-reporting.md`, `delivery/testing.md` (1,433 to about 300 lines), `ui/admin-ui.md` (1,280 to
about 550), ADR-006. The remaining pages keep their place and get the corrections the audits list.

**Catalogue**
- 8 capabilities: access control and entitlements; failure inspection and recovery; working client
  orders; market and reference data; history retention and archive; system monitoring and alerting;
  load runs and latency investigation; market connectivity (planned). That makes 28.
- About 43 functional and 20 non-functional requirements, and 8 use cases. Missing qualities are listed
  as not implemented, for example Kafka authentication, the throughput target, and backup and recovery.
- About 20 wrong statements, 4 citations that do not prove their requirement, and misfiled entries are
  corrected. Existing ids do not change.

**Technical debt register.** All nine open entries were checked against the code; none has been fixed
since it was written.
- Removed: TD-21 and TD-22. They are design notes for quotes, which are not built, and move to
  `capabilities/quotes.md`. The history sections ("Findings of the November review", "Resolved since
  the reviews") go too.
- Corrected: TD-15, TD-18, TD-19, TD-20, TD-23 (M to L) and TD-24. Unchanged: TD-16.
- Added, because the code or a review shows them and no entry does: TD-25 to TD-33. The most
  serious is **TD-25 (H)**: a replace that raises quantity or price is not checked against the
  account's pre-trade limits, so an amend can pass a limit that a new order cannot.

No runtime behaviour, API, message or data changes.

## Scope

### In scope

- Every document of `oms-knowledge-base/`, and the references to it from the rest of the repository.
- In oms-core only: comments that name a deleted page, and the relay measurement files with the test and
  build line that read them.
- Links in the open ticket SPEC-0144 to files that move.
- The checks in `tools/okf-check` and the golden queries in `tools/retrieval-evals`, where they name
  a page that goes or have to guard a new rule.
- Ranked suggestions for the semantic layer, as a page of the knowledge base.

### Out of scope

- Changes of behaviour in the services, including fixes for debt or defects that the review finds. They are
  reported, and recorded in the register where they are debt.
- Changes to the knowledge server. Suggestions that need one are named as candidates for `KS` tickets.
- Carrying out the semantic layer suggestions: the goal asks for suggestions, and which to do is the
  maintainer's choice.
- `storyboards/`, except for links to pages that go, and the generated `openwiki/`.

## Acceptance Criteria

- **AC-1** — Given the knowledge base, when its files are listed, then there is no review or assessment document, no `Assessment` type in the vocabulary, and a test fails when one is added.
- **AC-2** — Given the topics that the goal names, when the topic test runs, then each has exactly one page, linked from its folder's index: idempotence; transactions and locking; event sourcing principles and aggregates; order tree handling; Kafka consumer and producer setup with retry, error handling and dead-letter topics; core architecture; CQRS; command and query API; messaging; state machine; validations; task orchestrator and pipelines; event log.
- **AC-3** — Given the code samples of the knowledge base, when the reference test runs, then every Java type that a sample declares or a page names as an OMS class exists in the code, except on pages marked as planned, and the test fails for one that does not.
- **AC-4** — Given the technical debt register, when it is read, then it holds only open debt, each entry with a severity, a place that exists in the repository and a fix, and no entry for debt that is resolved.
- **AC-5** — Given the endpoints, commands, stream routes, scheduled jobs and UI screens in the code, when the coverage test runs, then each belongs to a capability, and the test fails for one that does not.
- **AC-6** — Given the capabilities, when the checker runs, then each has at least one requirement and one use case, and every requirement marked implemented cites code and a test that exist.
- **AC-7** — Given the semantic layer section, when it is read, then it has one page of ranked suggestions, each saying what to change, which server feature uses it, whether the server must change, and how to check it.
- **AC-8** — Given the finished knowledge base, when `okf-check`, its tests, `check-kb-refs` and `docs-check` run, then all pass with no reference to a deleted page.
- **AC-9** — Given the golden queries, updated for moved pages, when the knowledge server's retrieval evaluation runs on the new knowledge base, then recall@5 is at least 0.90 and MRR at least 0.80.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-knowledge-base (with `tools/okf-check` and `tools/retrieval-evals`), oms-core (comments and test resources), oms-price-service (README link) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | The knowledge server and the developer cockpit read the folder; moved pages keep their old id in `aliases` |
| Knowledge base | All sections |

## Open Questions

- [resolved] Are measurements reviews too? → assumption: no. Current figures stay, condensed into live
  pages; the dated reports go.
- [resolved] May the design papers for unbuilt features go? → assumption: yes, condensed into one roadmap
  page. The goal asks to remove concepts that the current architecture does not cover.
- [resolved] May the manifesto, the skill profiles and the architecture methodology go? → assumption: yes.
  They are generic, describe a larger team, and name tools that the project does not use. This is the
  maintainer's own voice more than any other page, so say so if one should stay.
- [resolved] Should the semantic layer suggestions be carried out? → assumption: no, only written down.
- [resolved] Is TD-25 severity H? → assumption: yes, it bypasses a risk control. Fixing it needs its own
  ticket.
- [resolved] Do "modules build alone" and "the code keeps to the architecture" become requirements? →
  assumption: no. Policies P-01 to P-19 already state them.
- [resolved] Which priorities do the new requirements get? → assumption: the audit's proposals, open to
  correction by the maintainer at any time.
