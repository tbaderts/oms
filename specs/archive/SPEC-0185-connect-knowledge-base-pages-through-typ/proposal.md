# Proposal — SPEC-0185: Connect knowledge base pages through typed relations

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The knowledge server can follow typed relations between pages: `getRelatedKnowledge` lists them in both
directions, and `relatedTo` limits a search to them. People see them in the KB Explorer. On the running
server (2026-12-30, `KB_RELATION_KEYS=capability,actors`) the graph has 213 relations, all between
capabilities, requirements, use cases and actors. The other 76 typed pages have none.

- **The path from "what" to "how" and "why" is missing.** Nobody can go from the capability *Order
  Cancellation* to the order lifecycle specification, or from there to ADR-004, by relation. The links in
  the text exist, but they have no type, so a tool cannot tell a specification from a passing mention.
- **A wrong relation would go unnoticed.** `okf-check` does not look at a `relations` block. The server
  only logs how many targets did not resolve.
- **A review cannot be recorded.** `okf-check` rejects the `verified` key (`OMS-UNVERIFIED`), so every
  search hit says *unverified*, also for a page that somebody has checked.
- **Three pages are out of date.** `semantic-layer/knowledge-graph.md` and `semantic-suggestions.md` say
  that no relation is active, and `tools/knowledge-server.md` does not know the OpenRouter embeddings that
  the server supports since 2026-12-29.

If nothing changes, agents that design a change keep finding the related pages by search alone, and can
miss the decision that a specification rests on.

## What Changes

- **Three relations** in a `relations` block of the front matter, declared on one side only:

  | Relation | Declared on | Points at |
  |---|---|---|
  | `specifies` | Specification, Interface, Domain Concept, Pattern, Architecture | Capability |
  | `decidedBy` | Specification, Interface, Domain Concept, Pattern, Architecture, Component | Decision |
  | `dependsOn` | Capability, Component | Capability, Component |

- **The pages get their relations.** This concerns 61 of the 76 pages: 13 specifications, 5 interfaces, 10 domain
  concepts, 5 patterns, 10 architecture pages, 10 components and 8 decisions. A decision declares nothing; it
  is connected by the pages that name it. Capabilities get a `dependsOn` where one is true.
- **`okf-check` checks relations.** An unknown relation name, a target that does not exist, or a source or
  target of the wrong type is an error. A page of the seven types without any relation, in either direction, gets a
  warning.
- **`okf-check` accepts `verified`**, a list of `{ by, at }`, and still rejects a malformed entry. The rule
  `OMS-UNVERIFIED` goes. The conventions say who may add which entry: a tool adds only its own, and
  only a person adds a `human:` entry.
- **Pages corrected:** the three named above, plus every page that describes the old rules (conventions,
  schema and constraints, the README of `okf-check`). The documented start command sets
  `KB_RELATION_KEYS=capability,actors`.

No service, API, message or data changes.

## Scope

### In scope

- The vocabulary, its description in `okf-conventions.md`, and the relations on the pages.
- The new rules in `tools/okf-check`, with tests, and the removal of `OMS-UNVERIFIED`.
- The outdated pages, and items 1, 2 and 5 of the suggestions marked as done.
- Before a page with an `OMS-DRIFT` warning is edited: a check of that page against the changed source. The
  commit of this ticket clears the warning, so it must not hide a page that is wrong.

### Out of scope

- Adding a `verified` entry to any page. This ticket makes reviews recordable; it does not review.
- A warning for pages without `verified`. It would list about 270 pages at once.
- The other suggestions (synonyms, tag vocabulary, `names`, section length, search tuning).
- Changes of the knowledge server or the KB Explorer, and of the running server's `.env`.
- Relations for concept papers, the glossary, methodologies, references and strategies (15 pages). The
  vocabulary has no fitting relation for them.
- Relations between requirements, use cases and actors: `capability` and `actors` already state them.

## Acceptance Criteria

- **AC-1** — Given a page with a `relations` block, when `okf-check` runs, then a relation name outside `specifies`, `decidedBy` and `dependsOn`, a block that is not a mapping of names to targets, and a target that matches no page are each reported as an error that names the page and the value, and the exit code is 1.
- **AC-2** — Given a page whose own type or whose target's type the relation does not allow, when `okf-check` runs, then it reports an error that names the relation and the type; given an allowed pair, with the target written as a bundle path or as an id such as `ADR-002`, then it reports none.
- **AC-3** — Given a Specification, Interface, Domain Concept, Pattern, Architecture, Component or Decision page that neither declares a relation nor is the target of one, when `okf-check` runs, then it prints a warning for that page and the exit code stays 0; a page that is only a target gets no warning.
- **AC-4** — Given the finished knowledge base, when its tests run, then every page of those seven types has a relation or is on a list of exemptions with a reason, every Decision is the target of at least one `decidedBy`, and every Capability that is `implemented` or `partial` is the target of a `specifies` or depends on a Component.
- **AC-5** — Given a page with `verified` entries by a tool or a person, when `okf-check` runs, then it reports no error; given an entry without `by` or `at`, with a malformed actor, or with a time without offset, then it reports an error.
- **AC-6** — Given the diff of this ticket, when it is searched for added `verified` entries in the front matter of knowledge base pages, then there are none.
- **AC-7** — Given the knowledge server's own relation code, when it reads the finished knowledge base with `capability,actors` as relation keys, then it reports 0 unresolved relations and more than 213 in total, and from the capability Order Cancellation it reaches the order lifecycle specification in one step and a Decision in two.
- **AC-8** — Given the finished pages, when they are read, then the conventions define the three relations with source and target types and say who adds a `verified` entry; the knowledge graph and suggestions pages no longer say that no relation is active; and the knowledge server page documents `EMBEDDINGS_PROVIDER`, `EMBEDDINGS_MODEL`, `OPENROUTER_API_KEY` and `OPENROUTER_DATA_COLLECTION`, and that page text and queries leave the computer with OpenRouter.
- **AC-9** — Given the finished knowledge base, when `okf-check`, its tests, `check-kb-refs`, `docs-check` and the knowledge server's retrieval evaluation run, then all pass, with recall@5 of at least 0.90 and MRR of at least 0.80.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-knowledge-base (with `tools/okf-check`) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | The knowledge server and the KB Explorer show the new relations after a restart, without a change of code. The developer cockpit's Health panel shows the new warning through `okf-check --json`, whose format stays the same |
| Knowledge base | Front matter of about 55 to 65 pages; text of `okf-conventions.md`, `semantic-layer/` (knowledge graph, suggestions, schema and constraints), `tools/knowledge-server.md`, `log.md` |

## Open Questions

- [resolved] The suggestions page allows `specifies` and `decidedBy` on fewer page types. Is the wider table above right? → assumption: yes. Without it, pages such as Observability and Retention and Archive, which describe how a capability works, could declare nothing, and the outbox message could not name ADR-005. Narrowing it later means removing lines.
- [resolved] Is a page without a relation an error or a warning? → a warning, as the goal says. AC-4 keeps today's pages complete through a test with a list of exemptions.
- [resolved] Should this ticket record its own checks as `verified`? → assumption: no. Setting a relation is not a review of the page, and an entry would claim one.
- [resolved] Does adding a relation change `updated`? → assumption: no, only pages whose text changes get a new `updated`. The date says when the content was last revised, and `OMS-AGE` depends on it.
- [resolved] Should `verified` be tied to `updated`, so that a later edit makes a review void? → assumption: not in this ticket. The conventions say that an entry covers the text as it was at that time.
