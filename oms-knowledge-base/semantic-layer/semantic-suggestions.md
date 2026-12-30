---
type: Strategy
title: "Suggestions for the Semantic Layer"
description: "Ranked suggestions for how the knowledge base can support the knowledge server's search, typed relations, scoped search and trust tiers, with the measurements behind them and a check for each."
tags: [semantic-layer, knowledge-server, search, relations, retrieval, strategy]
status: draft
updated: "2026-12-30T10:50:00Z"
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
**These are suggestions.** The maintainer picks. A change of the server needs a `KS` ticket in the knowledge-server repository.

No longer in the table:

- **Carried out:** items 1, 2 and 5 (SPEC-0185), items 9 and 13 (KS-0019), and the everyday-word queries of item 4 (SPEC-0186).
  Item 9 has no floors for semantic and hybrid search. Item 13 leaves storyboards out of search; the overview still lists them.
- **Tried and rejected:** items 11 and 12 (KS-0019), see [Experiments with embeddings](#rejected-experiments-with-embeddings).

## Where the semantic layer stands

**In place.** Every page has a type, a title, a description and tags. Each topic has one page, long
pages are split into named sections, each glossary term has its own heading, and dated reviews are not
in the bundle. Checked pages about built behaviour are `stable`.

**New on 30 December 2026** (SPEC-0185, KS-0019):

- **Relations are active.** The `relations` block connects specifications, interfaces, domain concepts, patterns, components,
  architecture pages and decisions, and the start command of the server names `capability` and `actors`. `okf-check` checks names, targets and types. See
  [Knowledge Graph](knowledge-graph.md#relations-that-the-knowledge-server-follows).
- **Folders can be left out of search**, for the OMS [`storyboards`](../tools/knowledge-server.md#leaving-folders-out-of-search).
- **Search with embeddings is measured**, see [below](#measured-with-embeddings).
- **Reviews can be recorded** in `verified`. No page has an entry yet, so each hit still says *unverified*.

**Not used yet.** Synonyms have one way in: search reads the title, description, tags and body, but not `names`, `id`
or `aliases`.

## Measured with embeddings

KS-0019 measured this knowledge base on 30 December 2026 with `baai/bge-m3`, without `storyboards`:

| Queries | Keyword recall@5 | Semantic recall@5 | Hybrid recall@5 |
|---|---|---|---|
| 52 golden | 1.000 | 0.962 | 1.000 |
| 30 everyday-word | 0.333 | 0.700 | 0.700 |

So the open problem is everyday words, and embeddings solve about half of it. The remaining 30 % are the ones to work on,
first of all with item 3. The queries and the commands are in
[Measuring search quality](../tools/knowledge-server.md#measuring-search-quality).

## Rejected experiments with embeddings

KS-0019 tried two changes of the index with the same queries and took both out again:

- **The page title and heading path in front of every embedded section** (item 11). Hybrid recall@5 of the everyday-word
  queries rose from 0.700 to 0.767, but the MRR of the golden queries fell by 0.026. The limit set beforehand was 0.010. Look at
  it again if everyday words count for more than exact ones.
- **`names` and `id` in the indexed metadata** (item 12). No gain. For the everyday-word queries, hybrid
  recall@5 stayed at 0.700 and MRR at 0.476, where a rise of at least 0.02 was required; semantic recall@5 fell from 0.700 to
  0.667. No page had `names`, so only the id was tested. Measure again once pages have names (item 8); until then, synonyms belong in the description and tags (item 3).

## Measurements behind the ranking

Measured on 28 December 2026, on copies of both repositories, **before** the overhaul of SPEC-0184 and the relations of
SPEC-0185. The server's own index code and its `RetrievalEvalTest` ran offline. **All search figures in this section are keyword search (BM25) only**;
for embeddings see [above](#measured-with-embeddings).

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

Ranked by value for effort. The numbers are those of the first version, because pages and tickets refer to them. Items 3 to
8 need only this repository; items 10 and 14 need a `KS` ticket.

| # | Change | Server feature | Server change | Check |
|---|---|---|---|---|
| 3 | Put the reader's words into descriptions and tags: everyday and industry terms next to ours | Metadata section of each page, keyword and semantic search | none | The [everyday-word queries](../tools/knowledge-server.md#measuring-search-quality) |
| 4 | Add relationship questions to the agent evals, such as which decision is behind a capability | `getRelatedKnowledge` | none | The agent evals pass with the new questions |
| 6 | Keep sections short: warn above 6,000 characters first, then lower the limit | Section search, citations, embeddings | none | New `okf-check` warning for long sections |
| 7 | Reduce tags to a listed vocabulary: merge variants (`execution` / `executions`, `logs` / `logging`) and drop tags that repeat the type (`functional`, `use-case`). Before the overhaul 142 of 260 tags were used once | `tag` filter, which matches exactly | none | A `tag_vocabulary` in the conventions, enforced like `type_vocabulary` |
| 8 | Give pages that agents look up by a term unique `names` | Lookup in `getRelatedKnowledge` and `relatedTo`, "Also known as" in the KB Explorer | none; search ignores `names` | New `okf-check` rule: a name belongs to one page |
| 10 | Fit sections to the embedding model: a limit of about 1,800 characters, or a model with a longer context | Semantic search | Pass `max-section-chars` through Docker Compose, or change the model | First confirm the cut on a running server; then the evaluation with embeddings |
| 14 | Answer "which pages describe this file?" from `sources`, for the updates that P-19 asks for | A new tool or a filter of `getRelatedKnowledge` | Reverse index of `sources` | A tool test; `okf-check` could offer the same without the server |

## Examples for the front matter

**Item 3, the reader's words.** For FR-057, the pre-trade limits:

```yaml
description: "Refuses an order that breaks an account's pre-trade limits (order size, notional, open exposure): the fat-finger and credit check."
tags: [pre-trade-limits, risk, fat-finger, credit-limit]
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
