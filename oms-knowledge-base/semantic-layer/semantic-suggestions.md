---
type: Strategy
title: "Suggestions for the Semantic Layer"
description: "Ranked suggestions for how the knowledge base can support the knowledge server's search, typed relations, scoped search and trust tiers, with the measurements behind them and a check for each."
tags: [semantic-layer, knowledge-server, search, relations, retrieval, strategy]
status: draft
updated: "2026-12-28T23:02:05Z"
sources:
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/ConceptRelations.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/OkfMetadata.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/index/SectionChunker.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/index/KnowledgeIndexService.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/index/RetrievalEvalTest.java"
  - resource: "https://ollama.com/library/mxbai-embed-large"
  - resource: "repo:tools/okf-check/okf-check.mjs"
  - resource: "repo:tools/retrieval-evals/oms-golden-queries.yaml"
  - resource: "repo:tools/agent-evals/oms-kb-agent-evals.yaml"
---
# Suggestions for the Semantic Layer

What the knowledge base could do to get more out of the [knowledge server](../tools/knowledge-server.md).
**These are suggestions; none of them is carried out.** The maintainer picks. A change of the server
needs a `KS` ticket in the knowledge-server repository.

## Where the semantic layer stands

**In place.** Every page has a type, a title, a description and tags. Each topic has one page, long
pages are split into named sections, each glossary term has its own heading, and dated reviews are not
in the bundle. Checked pages about built behaviour are `stable`.

**Not used yet.** The server can follow typed relations, limit a search to related pages and show how far a page
is trusted. The knowledge base feeds none of this:

- **No relation is active.** The documented start command names no relation keys, and no page has a `relations` block.
  The server's graph has 0 edges, and `relatedTo` finds only the page itself.
- **Trust is the same everywhere.** No page has `verified`, so each hit says *unverified*. `okf-check` rejects the
  key (`OMS-UNVERIFIED`).
- **Synonyms have one way in.** Search reads the title, description, tags and body. It does not read `names`, `id`
  or `aliases`.

## Measurements behind the ranking

Measured on 28 December 2026, on copies of both repositories, **before** the overhaul of SPEC-0184. The server's own
index code and its `RetrievalEvalTest` ran offline. **All search figures are keyword search (BM25) only.** Ollama was
not running, so nothing here measures semantic search.

**Relations:**

| Setting | Edges | Pages without an edge |
|---|---|---|
| As documented, no relation keys | 0 | 224 of 224 indexed files |
| `capability,actors` as relation keys | 127, all resolved | 105 of 224 |

The pages that stay without an edge are the specifications, domain concepts, patterns, components, interfaces and
decisions.

**Golden queries** (42 queries; required: recall@5 0.90, MRR 0.80):

| Variant | Recall@5 | MRR |
|---|---|---|
| All files | 0.976 | 0.767 |
| Without reviews | 0.976 | 0.781 |
| Without reviews and `storyboards/` | 0.976 | 0.781 |
| The same, with sections split at 1,800 characters | 0.976 | 0.781 |

The one miss was "which use cases and actors does order cancellation have". With the relation keys and
`relatedTo` set to the cancellation capability, UC-003 was the first hit.

**Everyday words** (16 queries such as "fat finger check on order size", written for the study):

| Variant | Recall@5 | MRR |
|---|---|---|
| As written | 0.688 | 0.398 |
| Synonyms added to `tags` | 0.875 | 0.609 |
| The same synonyms in `names` | 0.688 | 0.398 |

One person chose both the queries and the synonyms, so 0.875 shows that the mechanism works, not the gain to expect.

**Embedding limit (not confirmed).** The model `mxbai-embed-large` takes 512 tokens, very roughly 1,800 characters.
The server splits a section only above 6,000 characters, and Ollama cuts longer input by default. By that estimate
about a fifth of the text had no vector. Nobody has checked this on a running server.

## Ranked suggestions

Ranked by value for effort. Items 1 to 8 need only this repository or the way the server is started; items 9 to 14 need a
`KS` ticket.

| # | Change | Server feature | Server change | Check |
|---|---|---|---|---|
| 1 | Start the server with `KB_RELATION_KEYS=capability,actors`: add it to the documented start command and to the operator's `.env` | `getRelatedKnowledge`, `relatedTo`, relations panel of the KB Explorer | none | After the first page read, the log line "Relation graph built" shows relations, 0 unresolved and 2 configured relation keys |
| 2 | Connect specifications, interfaces, patterns, components and decisions with a `relations` block and a small fixed vocabulary: `specifies`, `decidedBy`, `dependsOn` | The same as item 1; the block is read without configuration | none | New `okf-check` rule: known relation name, target exists and has an allowed type; warning for such a page without an edge |
| 3 | Put the reader's words into descriptions and tags: everyday and industry terms next to ours | Metadata section of each page, keyword and semantic search | none | Item 4 |
| 4 | Add about 15 everyday-word queries to the golden queries, written by someone who did not choose the synonyms, and relationship questions to the agent evals | Retrieval evaluation, agent evals | none | Recall@5 and MRR stay above the floors with the new queries included |
| 5 | Record reviews in `verified`: a tool that checked a page against the code, a person who read it. Only a person adds a `human:` entry. Remove the rule `OMS-UNVERIFIED` in the same change | Trust tier on every hit, trust filter of the KB Explorer | none | `okf-check` accepts the key; new warning for an implemented Capability or Requirement without it |
| 6 | Keep sections short: warn above 6,000 characters first, then lower the limit | Section search, citations, embeddings | none | New `okf-check` warning for long sections |
| 7 | Reduce tags to a listed vocabulary: merge variants (`execution` / `executions`, `logs` / `logging`) and drop tags that repeat the type (`functional`, `use-case`). Before the overhaul 142 of 260 tags were used once | `tag` filter, which matches exactly | none | A `tag_vocabulary` in the conventions, enforced like `type_vocabulary` |
| 8 | Give pages that agents look up by a term unique `names` | Lookup in `getRelatedKnowledge` and `relatedTo`, "Also known as" in the KB Explorer | none, but search ignores `names` until item 12 | New `okf-check` rule: a name belongs to one page |
| 9 | Extend the retrieval evaluation to embeddings and to `relatedTo` per query. Do this before items 10 to 12 | Retrieval evaluation | Test and golden file format | The evaluation reports figures per search mode and fails when they drop |
| 10 | Fit sections to the embedding model: a limit of about 1,800 characters, or a model with a longer context | Semantic search | Pass `max-section-chars` through Docker Compose, or change the model | First confirm the cut on a running server; then item 9 |
| 11 | Put the page title and heading path in front of every embedded section, so that "Known gaps" says whose gaps | Semantic search | Text given to the embedding model | Item 9 with embeddings |
| 12 | Index `names` and `id` with the page's metadata, so that synonyms have a place of their own | Keyword and semantic search | Metadata section of the index | Golden queries plus the queries of item 4 |
| 13 | Leave folders out of the index per repository, here `storyboards/`, which is not part of the bundle and holds templates | Index, overview | A setting per repository | The overview lists no storyboard; golden queries do not drop |
| 14 | Answer "which pages describe this file?" from `sources`, for the updates that P-19 asks for | A new tool or a filter of `getRelatedKnowledge` | Reverse index of `sources` | A tool test; `okf-check` could offer the same without the server |

## Examples for the front matter

**Item 2, relations.** Declare a relation on one side; the server shows it on the other. Do not repeat `capability` or
`actors` here. A target is a path from the bundle root or an `id`:

```yaml
# domain/concepts/order-lifecycle.md
relations:
  specifies: [/capabilities/order-acceptance.md, /capabilities/order-cancellation.md]
  decidedBy: [ADR-002, ADR-004]
```

| Relation | Declared on | Target |
|---|---|---|
| `specifies` | Specification, Interface, Domain Concept, Pattern | Capability |
| `decidedBy` | Specification, Pattern, Component, Architecture | Decision |
| `dependsOn` | Capability, Component | Capability, Component |

Follow relations one step by default: at two steps an actor joins use cases that have nothing else in common.

**Item 3, the reader's words.** For FR-057, the pre-trade limits:

```yaml
description: "Refuses an order that breaks an account's pre-trade limits (order size, notional, open exposure): the fat-finger and credit check."
tags: [pre-trade-limits, risk, fat-finger, credit-limit]
```

**Item 5, a review.** One tool entry makes the page *machine-confirmed*, any `human:` entry *human-reviewed*. Use the
real reviewer and time:

```yaml
verified:
  - { by: "claude-code/<model>", at: "<time of the check>" }
```

**Item 8, a name for lookup:**

```yaml
# domain/model/outbox-message.md
names: [outbox, transactional outbox]
```

## Not worth doing now

- **A formal ontology, a graph database, or relations extracted by a model.** The bundle has a few hundred pages, and
  declared relations can be checked.
- **`covers`, `entity`, `commands` or `component` as relation keys.** Their values are class, topic and module names.
  None of the 89 values resolved to a page.
- **Copying `capability` and `actors` into `relations`.** It states each fact twice.
- **Typing every link in the text.** The server already shows links and "cited by".
- **Putting the page title into every generic heading.** MRR rose by 0.016 on the golden queries and fell by 0.037 on
  the everyday-word queries.
- **A picture of the graph.** No question was found that it answers better than the relations panel.
