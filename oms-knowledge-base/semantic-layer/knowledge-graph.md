---
type: Reference
title: "Knowledge Graph"
description: "The knowledge base as a graph: which relations between pages exist in front matter and links, which of them the knowledge server follows, and how to get from a capability to its specification and to the decision behind it."
tags: [knowledge-graph, semantic-layer, okf, links, relations, agents]
status: stable
updated: "2026-12-30T07:50:11Z"
sources:
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/ConceptLinks.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/ConceptRelations.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/RelationProperties.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/kb/RelatedKnowledgeTool.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/components/RelationsPanel.tsx"
  - resource: "repo:tools/okf-check/okf-check.mjs"
  - resource: "repo:tools/okf-check/test/kb-coverage.test.mjs"
---
# Knowledge Graph

The knowledge base is a graph stored as markdown: pages are the nodes, links and some front matter keys are
the edges. This page says which edges exist and which tool uses them.

## Nodes

A node is a concept, typed by its front matter `type`. The [conventions](../okf-conventions.md#document-types) list the
types. The server finds a node by its path, by its `id` (`FR-001`, `UC-001`, `ADR-001`), or by one of its `names`. No page
has `names` today.

## Edges in this bundle

| Edge | Stored as | Example | Points at a page |
|---|---|---|---|
| links to | a markdown link in the text | a capability → its specifications | yes |
| belongs to a capability | `capability` on a requirement or use case | FR-001 → Order Capture | yes |
| performed by | `actors` on a use case | UC-001 → Trader | yes |
| specifies | `relations` on a specification, interface, domain concept, pattern or architecture page | Order Lifecycle → Order Cancellation | yes |
| decided by | `relations` on the same types and on a component | Order Lifecycle → ADR-004 | yes |
| depends on | `relations` on a capability or component | Streaming Service → oms-core | yes |
| exercises | a requirement link in a use case | UC-001 → FR-001 | yes |
| was | `aliases` | Developer Cockpit ← `architecture/developer-cockpit` | a former path |
| replaced by | `superseded_by` on a deprecated page | none today: superseded pages are deleted | yes |
| described from | `sources` with `repo:` paths | FR-057 → `PreTradeLimitService.java` and its tests | no, a file |
| documents | `covers` on an interface, `entity` on a domain concept, `component` on a component | Message API → `kafka:oms_orders` | no, a name in the code |
| handles, offers | `commands` and `features` on a capability | Order Capture → `OrderCreateCmd` | no, a name in the code |

## Relations that the knowledge server follows

The [knowledge server](../tools/knowledge-server.md) knows two kinds of edges:

- **Links.** It indexes the links in the text and shows them as links and "cited by" when a page is read. They have no
  type, and they do not limit a search.
- **Typed relations.** They come from front matter. `getRelatedKnowledge` lists them in both directions, one to three
  steps far, and `relatedTo` limits a search to them. The [KB Explorer](../tools/kb-explorer.md) shows them in a panel.

It reads typed relations from two places:

| Place | Relations in this bundle | Needs a setting |
|---|---|---|
| The `relations` block | `specifies`, `decidedBy`, `dependsOn` | no |
| Front matter keys named in `KB_RELATION_KEYS`; the key becomes the relation name | `capability`, `actors` | yes: `capability,actors`, part of the [start command](../tools/knowledge-server.md#running-it-for-oms) |

What each relation means and which types it connects is in the
[conventions](../okf-conventions.md#relations-between-pages).

A target is a path from the repository root (`/capabilities/order-capture.md`), a relative path, an `id` or a name. A target
that matches no page is shown as unresolved. That is why `covers`, `entity` and `component` are no use as relation keys.

## From a capability to the decision behind it

It takes two calls, because the server follows relations in **one direction per walk**: a specification points at its
capability, and the same specification points at its decision.

| Call | Answer |
|---|---|
| `getRelatedKnowledge("capabilities/order-cancellation.md", relation="specifies")` | the pages that specify the capability, among them [Order Lifecycle](../domain/concepts/order-lifecycle.md) |
| `getRelatedKnowledge("domain/concepts/order-lifecycle.md", relation="decidedBy")` | ADR-002 and ADR-004 |

A larger `depth` does not replace the second call: from the capability it goes on to pages that point at the
specification, not to those that the specification points at.

The way back works alike: `getRelatedKnowledge("ADR-004", relation="decidedBy")` lists every page that rests on the decision,
which are the pages to check when the decision changes.

## Edges that the checks use

- **`okf-check`** checks that links, `relations`, `capability`, `actors`, `superseded_by` and `repo:` sources point at something that
  exists, that a relation connects allowed types, and that a use case exercises every requirement. It warns about a page that
  should have a relation and has none.
- **The coverage tests** compare `commands`, `features`, `covers` and `entity` with the code. See
  [Schema and Constraints](schema-and-constraints.md).
- **The [developer cockpit](../tools/developer-cockpit.md)** shows a capability with its use cases and requirements.

## Known gaps

- No walk turns around, so the decisions of a capability need the second call.
- Concept papers, the glossary, methodologies, references and strategies have no typed relation; no relation fits them.
- No tool answers "which pages cite this file?" from `sources`.

The last one is in the [Suggestions for the Semantic Layer](semantic-suggestions.md).
