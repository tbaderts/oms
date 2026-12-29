---
type: Reference
title: "Knowledge Graph"
description: "The knowledge base as a graph: which relations between pages exist in front matter and links, which of them the knowledge server follows by default, and which it follows once relation keys are configured."
tags: [knowledge-graph, semantic-layer, okf, links, relations, agents]
status: stable
updated: "2026-12-28T22:45:55Z"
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

The server reads typed relations from two places:

| Place | State for the OMS |
|---|---|
| A `relations` block that maps a relation name to targets | Read by default; no page has one |
| Front matter keys named in `KB_RELATION_KEYS`; the key becomes the relation name | Off: the start command does not set it. `capability` and `actors` would work as they are |

**So today the server has no typed relations for this knowledge base.** `getRelatedKnowledge("FR-001")` finds the page
and answers that no relations are declared.

A target is a path from the repository root (`/capabilities/order-capture.md`), a relative path, an `id` or a name. A target
that matches no page is shown as unresolved. That is why `covers`, `entity` and `component` are no use as relation keys.

## Edges that the checks use

- **`okf-check`** checks that links, `capability`, `actors`, `superseded_by` and `repo:` sources point at something that
  exists, and that a use case exercises every requirement. It does not check a `relations` block.
- **The coverage tests** compare `commands`, `features`, `covers` and `entity` with the code. See
  [Schema and Constraints](schema-and-constraints.md).
- **The [developer cockpit](../tools/developer-cockpit.md)** shows a capability with its use cases and requirements.

## Known gaps

- No typed relations are active, and specifications, patterns, interfaces and decisions declare none.
- No tool answers "which pages cite this file?" from `sources`.

Both are in the [Suggestions for the Semantic Layer](semantic-suggestions.md).
