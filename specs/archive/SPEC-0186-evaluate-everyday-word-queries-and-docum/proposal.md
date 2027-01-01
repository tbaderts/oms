# Proposal — SPEC-0186: Evaluate everyday-word queries and document search exclude

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

People and AI agents often ask in other words than our pages use. The 52 golden queries do not show that,
because they mostly use the words of the pages: keyword and hybrid search both find 100 % of them.
knowledge-server ticket KS-0019 measured 30 everyday-word queries on this knowledge base on 2026-12-30:
keyword search finds an expected page among the first five for 33 %, hybrid search for 70 %. Those queries
are only in that ticket's archive, so the evaluation that this repository documents does not run them.

The pages are behind as well. On 2026-12-30 the chat of the running server answered that no folder can be
left out of search, because [Knowledge Server](../../../oms-knowledge-base/tools/knowledge-server.md) does
not mention `KB_REPO_SEARCH_EXCLUDE`. [Suggestions for the Semantic
Layer](../../../oms-knowledge-base/semantic-layer/semantic-suggestions.md) says that nothing there measures
semantic search, and still recommends two changes that KS-0019 tried and rejected. If nothing is done,
someone may try them again.

## What Changes

- The golden file gets a second set, `everyday`, with the 30 queries of KS-0019. The evaluation reports it
  separately. The 52 golden queries and both floors do not change.
- The knowledge base describes how to leave folders out of search and recommends it for `storyboards`, and
  how to run the evaluation with embeddings, including what is then sent to a provider.
- The pages about search give the figures of KS-0019. Suggestions that are done or were rejected are no
  longer listed as open, and the reasons are kept.

## Scope

### In scope

- `tools/retrieval-evals/oms-golden-queries.yaml`.
- The pages listed under Impact.

### Out of scope

- Improving the pages so that more everyday queries succeed (suggestion 3). That is the next step, and this
  ticket makes it measurable.
- Floors for the everyday queries or for semantic and hybrid search.
- Relationship questions in the agent evals (the second half of suggestion 4).
- Changes in the knowledge-server repository.
- Running the evaluation in CI.

## Acceptance Criteria

- **AC-1** — Given the golden file, when it is compared with its version before this ticket and with `oms-queries.yaml` of KS-0019, then the 52 golden queries, their expected pages, the floors and `excludeFolders` are unchanged, and `everyday` holds the 30 queries of KS-0019 with the same expected pages.
- **AC-2** — Given the changed golden file and pages, when kb-server's `RetrievalEvalTest` runs with them without an embedding provider, then it passes, which includes that every expected page exists, and reports both sets separately.
- **AC-3** — Given the changed pages, when the evaluation runs with embeddings and `storyboards` left out, then recall@5 of hybrid search is at least 1.000 for the golden set and 0.700 for the everyday set, as in KS-0019, and the result is recorded in `verification.md`.
- **AC-4** — Given the Knowledge Server page, when it is read, then it names `KB_REPO_SEARCH_EXCLUDE`, says what happens to the pages of a left-out folder, uses it for `storyboards` in the start command, and gives the command of the evaluation with embeddings with a warning that the text goes to the provider.
- **AC-5** — Given a search for how to leave a folder out of search, when it runs on the running kb-server after a restart, then the section that describes it is among the first five results.
- **AC-6** — Given the suggestions page, when it is read, then items 9, 11, 12 and 13 are not listed as open, item 4 lists only its open half, both rejected experiments are described with their figures and the reason, and no sentence claims that semantic search was never measured.
- **AC-7** — Given the changed knowledge base, when `okf-check` and `docs-check` run, then both report no error.

## Impact

| Area | Impact |
|---|---|
| Modules | `oms-knowledge-base`; the golden file in `tools/retrieval-evals` belongs to no module |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none. kb-server shows the new pages after a restart |
| Knowledge base | `tools/knowledge-server.md`, `semantic-layer/semantic-suggestions.md`, `semantic-layer/schema-and-constraints.md`, `capabilities/non-functional-requirements/NFR-009-knowledge-retrieval-quality.md`, `okf-conventions.md` (storyboards and search), `log.md` |

## Open Questions

- [resolved] May the evaluation for AC-3 send the changed OMS pages and the queries to OpenRouter, as in KS-0019? → assumption: yes, with `data_collection: deny`; the running kb-server already sends the same text. The approval of this proposal confirms it.
- [resolved] May the running kb-server container be restarted for AC-5? → assumption: yes, a restart of that container only.
- [resolved] Do the changed pages count as a regression if a figure drops? → assumption: recall is checked (AC-3); a small change of MRR is recorded, not judged, because new text always moves some ranks.
