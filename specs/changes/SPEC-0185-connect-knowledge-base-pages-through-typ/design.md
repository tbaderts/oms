# Design — SPEC-0185: Connect knowledge base pages through typed relations

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **The checker** is `tools/okf-check/okf-check.mjs`. `checkBundle` parses every page once and passes the map to
  `checkStructure`, `checkReview`, `checkIndexes` and `checkFreshness`. Errors fail the check, warnings do not. The closest
  existing rules are `OMS-UC` (its `actors` must resolve to `Actor` pages) and the warnings of `checkFreshness`.
- **`verified`** is read in `checkConcept`: it always reports `OMS-UNVERIFIED`, then checks the actor and the
  time. A missing `at` passes, because `instant` ignores an absent value.
- **The server** (`ConceptRelations.java`, knowledge-server) reads a `relations` block without configuration. A
  target is a path or an `id`; a self reference is dropped, and `index.md` and `log.md` are not pages. `walk` follows
  **one direction at a time**: with depth 2 it goes in-in or out-out, never in-out.
- **The pages.** I read the headings, the opening and the links of all 61 pages of the seven types, and the
  text of the capabilities and decisions. The map below comes from that.
- Knowledge base pages read: `okf-conventions.md`, all of `semantic-layer/`, `tools/knowledge-server.md`.

## Approach

### 1. Checker (`tools/okf-check/okf-check.mjs`)

The vocabulary is an exported constant next to `PROVENANCE_TYPES`:

```js
const DESCRIBING = ['Specification', 'Interface', 'Domain Concept', 'Pattern', 'Architecture'];
export const RELATIONS = {
  specifies: { from: DESCRIBING, to: ['Capability'] },
  decidedBy: { from: [...DESCRIBING, 'Component'], to: ['Decision'] },
  dependsOn: { from: ['Capability', 'Component'], to: ['Capability', 'Component'] },
};
/** Types whose pages should have a relation, declared or received. */
export const RELATED_TYPES = [...DESCRIBING, 'Component', 'Decision'];
```

`checkRelations(bundle, concepts, parsed, err, warn)` runs after `checkStructure`. It returns the valid edges
`[{ source, name, target }]`, which `checkBundle` adds to its result as `relations`, so that the tests of the real bundle use
the checker's own reading. `--json` does not print them; its format stays the same.

| Finding | Rule | Level |
|---|---|---|
| `relations` is not a mapping, or a value is not a non-empty list of strings | `OMS-REL` | error |
| Unknown relation name | `OMS-REL` | error |
| Target matches no page (also: `index.md`, `log.md`, an anchor, a URL), or is the page itself, or is listed twice | `OMS-REL` | error |
| Type of the page or of the target is not allowed | `OMS-REL` | error |
| A page of `RELATED_TYPES` outside `archive/` without a valid edge in either direction | `OMS-UNRELATED` | warning |

A target with `/` or ending in `.md` is a path, resolved with `resolveLink`; anything else is an `id`, compared exactly.
A target with `#`, `?` or `%`, and a root path with `.` or `..` in it, is refused, because the server would not resolve it.

**`verified`:** `OMS-UNVERIFIED` goes. A value that is not a non-empty list of mappings is `OMS-VERIFIED`; a missing or
malformed `by` is `OKF-ACTOR`, a missing or malformed `at` is `OKF-TIME`.

### 2. Relations of the pages

Rules for the map: `specifies` only where a reader learns how that capability behaves, not for every mention; `decidedBy`
only where the page rests on the decision; `dependsOn` only for what is needed at run or build time. Paths are written from the
bundle root, decisions by id.

| Page | specifies | decidedBy |
|---|---|---|
| **Specifications** | | |
| `domain/concepts/order-lifecycle` | order-acceptance, order-rejection, order-cancellation, order-replace, order-expiry-and-close | ADR-002, ADR-004 |
| `domain/concepts/order-tree` | client-order-working, order-cancellation, order-replace | |
| `domain/concepts/execution-reporting` | execution-processing | ADR-004 |
| `architecture/concepts/projections` | order-query, failure-recovery | ADR-008 |
| `framework/exception-handling` | order-capture, failure-recovery | |
| `framework/query-engine` | order-query | ADR-003 |
| `framework/state-machine`, `framework/task-orchestrator` | | ADR-004 |
| `framework/validation-engine` | order-capture, client-order-working, order-replace, execution-processing | ADR-004 |
| `ui/admin-ui` | admin-ui, real-time-streaming, failure-recovery, access-control | |
| `ui/design-system` | admin-ui | |
| `ui/order-entry` | admin-ui, order-capture | |
| `delivery/testing` | none: exempt, see Decisions | |
| **Interfaces** | | |
| `command-api` | order-capture, client-order-working, order-acceptance, order-rejection, order-cancellation, order-replace, order-expiry-and-close, execution-processing, failure-recovery, access-control | ADR-007 |
| `query-api` | order-query, event-sourcing-and-replay, failure-recovery, access-control, market-and-reference-data | ADR-003, ADR-007 |
| `message-api` | event-publication, order-capture, client-order-working, order-acceptance, order-rejection, order-cancellation, order-replace, order-expiry-and-close, execution-processing | ADR-001, ADR-005 |
| `market-data-api` | market-and-reference-data | |
| `rest-read-api` | order-query | |
| **Domain concepts** | | |
| `order` | order-capture, order-sla-monitoring | |
| `order-state` | order-acceptance, order-rejection, order-cancellation, order-replace, order-expiry-and-close | ADR-004 |
| `order-quantities` | execution-processing, client-order-working | |
| `execution` | execution-processing | |
| `order-event` | event-sourcing-and-replay | ADR-002 |
| `order-execution-projection` | order-query, event-publication | |
| `command-log` | order-query, event-sourcing-and-replay | |
| `outbox-message` | event-publication, failure-recovery | ADR-005 |
| `reference-data` | market-and-reference-data, order-capture | |
| `quote-and-quote-request` | quotes | |
| **Patterns** | | |
| `contract-first-codegen`, `service-template` | | ADR-001 |
| `kafka-messaging` | event-publication, failure-recovery | ADR-005 |
| `transaction-handling` | | ADR-005 |
| `logging-and-tracing` | monitoring-and-alerting | |
| **Architecture** | | |
| `concepts/event-sourcing` | event-sourcing-and-replay | ADR-002, ADR-008 |
| `concepts/idempotence` | execution-processing | ADR-005 |
| `concepts/retention-and-archive` | retention-and-archive | ADR-003 |
| `concepts/state-store` | order-query, retention-and-archive | ADR-002, ADR-003 |
| `context/c4-model` | | ADR-001 to ADR-008, as its section "Decisions behind this architecture" lists them |
| `framework/core-architecture` | | ADR-002, ADR-003, ADR-004, ADR-005 |
| `framework/cqrs` | order-query | ADR-003 |
| `framework/event-log` | event-sourcing-and-replay | ADR-002 |
| `infrastructure/local-docker-stack` | | ADR-006, ADR-007 |
| `infrastructure/observability` | monitoring-and-alerting, order-sla-monitoring, failure-recovery | |

| Component | dependsOn | decidedBy |
|---|---|---|
| oms-core | oms-contracts, price-service | ADR-002, ADR-003, ADR-004, ADR-005, ADR-007, ADR-008 |
| oms-contracts | | ADR-001 |
| oms-ui | oms-contracts, oms-core, streaming-service, price-service | ADR-007 |
| streaming-service | oms-contracts, oms-core | ADR-007 |
| exchange-simulator | oms-contracts, oms-core, price-service | |
| price-service | oms-contracts | |
| mission-control | oms-core, exchange-simulator | |
| kb-explorer | knowledge-server | |
| knowledge-server, developer-cockpit | connected as a target | |

| Capability | dependsOn |
|---|---|
| admin-ui | oms-ui |
| exchange-simulation | exchange-simulator, event-publication |
| knowledge-services | knowledge-server, kb-explorer, developer-cockpit |
| load-testing | mission-control, exchange-simulation |
| market-and-reference-data | price-service |
| real-time-streaming | streaming-service, event-publication, order-query |
| retention-and-archive | order-expiry-and-close |
| booking-integration, post-trade-analytics (planned) | event-publication |

Every implemented or partial capability is covered: 19 of the 22 by `specifies`, and exchange simulation, knowledge services and
load testing by their component.

The block goes in as the last key of the front matter:

```yaml
relations:
  specifies: [/capabilities/order-cancellation.md, /capabilities/order-replace.md]
  decidedBy: [ADR-004]
```

### 3. Text of the pages

See Knowledge Base Updates.

## Contract Changes

None — no OpenAPI, Avro or IPC contract changes. The output of `okf-check --json` keeps its shape; two rule names are
new (`OMS-REL`, `OMS-UNRELATED`), `OMS-VERIFIED` replaces `OMS-UNVERIFIED`. The developer cockpit shows rule names as text.

## Data & Persistence

None — the front matter of the pages is the only data. Reverting the commit removes the relations.

## Events & Messaging

None — nothing is published.

## Domain, State & Orchestration

None — no domain behaviour changes.

## Alternatives & Decisions

- **The vocabulary is a constant in the checker**, and a test compares it with the table in `okf-conventions.md`. Rejected:
  front matter of the conventions, like `type_vocabulary`. Three names with two type lists each would need a nested
  format, and a new relation needs a decision anyway.
- **A relation is declared on the page that describes, decides on or depends**, never on both sides. Rejected: a
  `specifiedBy` list on each capability. It would state each fact twice.
- **`delivery/testing.md` is the one exemption.** It says how code is tested, which is no capability, and no decision
  covers it. A relation only to silence the warning would be false. Its `OMS-UNRELATED` warning stays, and the test names the reason.
- **The second step goes through the specification.** The server cannot turn around within one walk, so
  `getRelatedKnowledge` on a capability gives its specifications, and on a specification its decisions. The knowledge
  graph page says so. Rejected: `decidedBy` on capabilities, because a capability says what users can do, and the
  decision belongs to the "how". A walk in both directions is a candidate for a `KS` ticket.
- **`verified` must be a list**, as OKF defines it, although the server also reads a single mapping. One form is easier to
  extend with the next review.
- **AC-7 runs on a container of its own**: the existing image `kb-server:latest`, another port, embeddings off, the
  knowledge base mounted read-only. The maintainer's running server is not touched; it shows the relations after
  its next restart.
- **Pages with a drift warning.** Six pages that get a relation have one. Compared with commit 198a99e:
  `oms-contracts.md` misses the new listing endpoint and is corrected. `state-store.md`, `message-api.md`, `cqrs.md`,
  `exception-handling.md` and `local-docker-stack.md` still match: the change added the instrument sync settings, one
  changelog include, a second controller to an exception handler and an exemption in a smoke test, none of which they
  describe. The other pages with a warning are not edited and keep it.
- **Changed during implementation: the test of the suggestions page accepts gaps in the numbers.** It required 1, 2, 3 and
  so on. Items 1, 2 and 5 are gone, and the other items name each other by number, so the test now requires rising
  numbers. Rejected: renumbering, which would change every reference.
- **Changed during implementation: `tools/kb-explorer.md` is corrected too.** It said that the relations panel is hidden on every OMS page.
- **Changed during verification: the map got 18 more `specifies` and one more `decidedBy`, and lost one `dependsOn`.** The reviews compared it with the text of
  the pages. The Message API carries the same commands as the Command API; seven other pages describe a capability that the map left out;
  Core Architecture names ADR-003. The developer cockpit works without the knowledge server, so it does not depend on it.
  The rules of the map did not change.

## Risks & Mitigations

- **A relation that is wrong but valid.** No check can see it. The map is in this design for review, and the acceptance
  review samples it against the pages.
- **`updated` stays, so a relation is invisible in the age of a page.** Intended; git shows it.
- **Too many relations make them useless.** The rules above keep `specifies` narrow. The Command API has ten and the
  Message API nine, because they carry that many capabilities' commands.
- **Search quality drops because of longer front matter.** The server indexes only title, description and tags of it. AC-9 measures it.
- **Existing tests count warnings.** The fixtures get relations where the new warning would disturb them.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (node) | okf-check.test.mjs#relations: names, form and targets (OMS-REL) | one variant per bad form, name and target, and exit code 1 from the CLI |
| AC-2 | unit (node) | okf-check.test.mjs#relations: types of both ends (OMS-REL) | wrong source type, wrong target type; allowed pairs by path and by id |
| AC-3 | unit (node) | report.test.mjs#OMS-UNRELATED warns about a page without a relation | page with none warned, page that is only a target not, exit code 0 |
| AC-4 | unit (node) | kb-content.test.mjs#every page that can have a relation has one | exemptions with a reason and still needed; every Decision and every built Capability connected |
| AC-5 | unit (node) | okf-check.test.mjs#verified records reviews | tool and human entries pass; missing `by`, missing `at`, bad actor, bad time, no list fail |
| AC-6 | tool run | `git diff` over `oms-knowledge-base/`, front matter only | no added `verified` |
| AC-7 | unit (node) and tool run | kb-content.test.mjs#a capability leads to its specification and to the decision; kb-server container | the path in the checker's edges; the server's log line and its `getRelatedKnowledge` answers |
| AC-8 | unit (node) | kb-content.test.mjs#the relation and review rules are documented | the conventions table equals `RELATIONS`; the four settings are on the server page; no page says that no relation is active |
| AC-9 | tool run | okf-check, its tests, check-kb-refs, docs-check; RetrievalEvalTest of kb-server | exit 0; recall@5 ≥ 0.90 and MRR ≥ 0.80 with keyword search |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No contract or generated model changes |
| P-03 | Never edit generated code | n/a | Generated code is not touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No state changes |
| P-06 | Kafka only through the transactional outbox | n/a | No messages change |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema changes |
| P-08 | Concurrency and idempotency are explicit | n/a | No runtime behaviour changes |
| P-09 | Commands and queries stay separate | n/a | No runtime behaviour changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No runtime behaviour changes |
| P-11 | Layering and conventions | comply | The new rules sit beside the existing ones in `okf-check.mjs`, in the same form (`checkX(…, err)`) |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No API errors; checker findings keep their format |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Node tests are written first and seen red; AC-6, AC-7 and part of AC-9 are tool runs recorded as evidence |
| P-15 | Observability | n/a | No runtime code |
| P-16 | Security | comply | The OpenRouter key is documented by variable name only, with the note that page text leaves the computer |
| P-17 | Simplicity and dependencies | comply | No new dependency; three relations, two rules, no configuration |
| P-18 | Modules build standalone | comply | `tools/okf-check` keeps its own package and tests |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `okf-conventions.md`: new section on relations (vocabulary, types, how to write a target, one side only); `verified` in the
  key table and under *Trust*, with who adds which entry and that an entry covers the text as it was then.
- `semantic-layer/knowledge-graph.md`: the new edges, what the server reads by default and by key, one direction per walk.
- `semantic-layer/semantic-suggestions.md`: items 1, 2 and 5 move from the table to a list of what is done; the numbers of the other
  items stay. The measurements stay, marked as taken before the relations.
- `semantic-layer/schema-and-constraints.md`: the new rules, without `OMS-UNVERIFIED` and the two gaps that close.
- `tools/knowledge-server.md`: start command with `KB_RELATION_KEYS=capability,actors`; the settings
  `EMBEDDINGS_PROVIDER`, `EMBEDDINGS_MODEL`, `OPENROUTER_API_KEY`, `OPENROUTER_DATA_COLLECTION`; what is sent to OpenRouter.
- `capabilities/knowledge-services.md`, `FR-045` and `delivery/ai-augmented-development.md`: no longer say that relations are off.
- `architecture/context/oms-contracts.md`: the listing endpoint of the market data contract.
- Relations on the pages of the map above. `log.md`: one entry. Outside the bundle: `tools/okf-check/README.md`.
