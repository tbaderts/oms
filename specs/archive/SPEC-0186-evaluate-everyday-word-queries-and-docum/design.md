# Design — SPEC-0186: Evaluate everyday-word queries and document search exclude

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `tools/retrieval-evals/oms-golden-queries.yaml` holds 52 queries and the floors. kb-server's
  `RetrievalEvalTest` reads the file; since KS-0019 it also reads an `everyday` list and reports it
  without floors, and `-Pkb.eval.embeddings` adds semantic and hybrid search.
- `../knowledge-server/specs/archive/KS-0019-…/oms-queries.yaml` holds the same 52 queries and the 30
  everyday ones; `measurements.md` next to it has the figures of both experiments.
- `tools/knowledge-server.md` is the page about running the server for the OMS: start command, settings
  table, how the index works, the evaluation command.
- `semantic-layer/semantic-suggestions.md` lists items 3, 4 and 6 to 14 as open. SPEC-0185 removed the
  items it finished from the table and named them in the introduction; this ticket does the same.

## Approach

**1. Golden file.** The 30 queries go to the end under `everyday:`, copied from KS-0019 without a change.
The header comment explains the second set, that it has no floors, and points to the page for the run with
embeddings. The lines of the existing queries stay as they are.

**2. `tools/knowledge-server.md`.**
- The start command and the settings table get `KB_REPO_SEARCH_EXCLUDE` (and `KB_REPO2_SEARCH_EXCLUDE`).
- New section *Leaving folders out of search*: what happens to the pages (not searched, no embedding, not
  sent to a provider; still in the overview, readable and linked), what the value looks like, that a wrong
  one stops the start, and why the OMS leaves out `storyboards`.
- The evaluation gets a section of its own, *Measuring search quality*, taken out of *How the index works*:
  both query sets, the command, the variant with embeddings and its warning, and the figures of 2026-12-30.

**3. `semantic-layer/semantic-suggestions.md`.**
- Items 9, 11, 12 and 13 leave the table; the introduction names them. Item 4 keeps only the relationship
  questions. References to those items in the remaining rows are adjusted.
- New section *Measured with embeddings* with the figures of KS-0019.
- *Not worth doing now* gets the two rejected experiments with figures and reason: titles in the embedded
  text (everyday recall@5 0.700 → 0.767, golden MRR −0.026, allowed −0.010) and `names` and `id` in the
  metadata (no gain; no page has `names`, so only the id was tested).
- The sentence that nothing measures semantic search is limited to the study of 28 December.

**4. Smaller pages.** `schema-and-constraints.md` and NFR-009: the everyday set and the link to the new
section. `okf-conventions.md`: storyboards are also left out of search. `log.md`: an entry for today.

## Contract Changes

None — no API or message changes.

## Data & Persistence

None — the golden file gets one more key, which its only reader already knows.

## Events & Messaging

None — documentation and evaluation data only.

## Domain, State & Orchestration

None — documentation and evaluation data only.

## Alternatives & Decisions

- **Decision: the same file for both sets** — rejected: a second file, because one run could then not report
  both.
- **Decision: the queries unchanged from KS-0019** — rejected: improving them, because the figures would no
  longer be comparable.
- **Decision: a section of its own for leaving folders out** — rejected: only a row in the settings table,
  because search returns sections, and AC-5 asks that this one is found.
- **Decision: figures with their date in two places only**, Knowledge Server (how good is search) and the
  suggestions (what was tried); other pages link there.
- **Decision: a check script in the ticket folder** for AC-1, AC-4, AC-5 and AC-6 — rejected: a permanent
  check in `tools/`, because it would test the wording of single pages for ever.
- No new dependency.
- Changed during implementation: the rejected experiments have a section of their own instead of a place in
  *Not worth doing now*, because that longer, mixed section became a hit for an unrelated everyday query and
  pushed the glossary out of its first five results (AC-3 measured 0.667).

## Risks & Mitigations

- **New text changes the ranking.** Pages that quote search queries can become hits for them. The pages
  give figures and no everyday query texts beyond the ones already there; AC-3 measures the result.
- **Figures get old.** They carry their date and the ticket.
- **Text goes to OpenRouter** for AC-3: approved with the proposal.

## Test Strategy

`check.py` stands for the script in this ticket's folder.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | script | `check.py golden` | Queries, floors and `excludeFolders` equal the file at `HEAD` before the ticket; `everyday` equals KS-0019's |
| AC-2 | evaluation | kb-server `RetrievalEvalTest`, all three tests, without a provider | Floors, existing pages, coverage; figures for both sets |
| AC-3 | evaluation | kb-server `RetrievalEvalTest` with `-Pkb.eval.embeddings=openrouter` and `storyboards` left out | Hybrid recall@5 at least 1.000 and 0.700 |
| AC-4 | script | `check.py pages` | The variable, the start command, the evaluation command and the warning are on the page |
| AC-5 | e2e | `check.py live` against the restarted kb-server | The new section is among the first five results of keyword and hybrid search |
| AC-6 | script | `check.py pages` | Items 9, 11, 12, 13 are not in the table; both experiments and their figures are there |
| AC-7 | script | `okf-check`, `docs-check` (in `spec verify`) | No error |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No API or message changes |
| P-03 | Never edit generated code | n/a | `openwiki/` and generated code are not touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No state change |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka message |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No runtime code |
| P-09 | Commands and queries stay separate | n/a | No runtime code |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No runtime code |
| P-11 | Layering and conventions | n/a | No runtime code |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No runtime code |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | The evaluation and a check script prove each criterion; the script fails before the change |
| P-15 | Observability | n/a | No runtime code |
| P-16 | Security | comply | The OpenRouter key is read from the environment and never printed or stored; only the approved text is sent, with `data_collection: deny`; the page warns about it |
| P-17 | Simplicity and dependencies | comply | No new dependency; the evaluation already reads `everyday` |
| P-18 | Modules build standalone | comply | No build file changes |
| P-19 | Documentation follows behaviour | comply | The pages are the subject of the ticket; `updated` and `log.md` are set |

## Knowledge Base Updates

- `tools/knowledge-server.md`: leaving folders out, measuring search quality.
- `semantic-layer/semantic-suggestions.md`: done and rejected items, figures with embeddings.
- `semantic-layer/schema-and-constraints.md`, `capabilities/non-functional-requirements/NFR-009-knowledge-retrieval-quality.md`: the everyday set.
- `okf-conventions.md`: storyboards and search.
- `log.md`: an entry for 2026-12-30.
