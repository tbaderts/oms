# Verification — SPEC-0186: Evaluate everyday-word queries and document search exclude

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Golden set unchanged, 30 everyday queries equal KS-0019 | `check.py golden`: 3 of 3 ok, against commit `b5ebd0a3` and `oms-queries.yaml` of KS-0019 | PASS |
| AC-2 | Evaluation passes without a provider, both sets reported | `RetrievalEvalTest` (kb-server), run by the reviewer without embeddings: 3 tests, 0 failures, 0 skipped; `expectedPathsExist` covers both sets | PASS |
| AC-3 | Hybrid recall@5 ≥ 1.000 golden and ≥ 0.700 everyday with embeddings | `RetrievalEvalTest` with `-Pkb.eval.embeddings=openrouter` on the final pages: 1.000 and 0.700, table below | PASS |
| AC-4 | Knowledge Server page describes the setting and the evaluation | `check.py knowledge-server`: 5 of 5 ok; the reviewer compared the text with the code | PASS |
| AC-5 | The new section is found on the running server | `check.py live` after the restart with the final pages: 4 of 4 ok (two queries, keyword and hybrid) | PASS |
| AC-6 | Suggestions page is up to date | `check.py suggestions`: 7 of 7 ok | PASS |
| AC-7 | `okf-check` and `docs-check` report no error | evidence/oms-knowledge-base-1.log and evidence/oms-knowledge-base-4.log: 0 errors each | PASS |

Final measurement for AC-3, 30 December 2026: 276 documents, 1476 sections, all with a vector, `baai/bge-m3` through
OpenRouter with `data_collection: deny`, `storyboards` left out. Recall@5 / MRR:

| Set | Keyword | Semantic | Hybrid |
|---|---|---|---|
| Golden (52) | 1.000 / 0.896 | 0.962 / 0.797 | 1.000 / 0.904 |
| Everyday (30) | 0.333 / 0.212 | 0.700 / 0.471 | 0.700 / 0.476 |

## Goal Assessment

Met. The everyday-word queries are part of the evaluation, the exclusion from search and the evaluation with embeddings are
documented, and the pages no longer list finished work as open.

Two limits. The everyday result is exactly at the limit of AC-3: during the work, one longer section on the suggestions page
moved it to 0.667, and splitting that section by topic brought it back. The everyday queries have no floor, so a later
drop does not fail the test; it shows only in the report.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract changed |
| P-02 | Specification before code, generated models only | N/A | No API or message changed |
| P-03 | Never edit generated code | N/A | No generated file changed |
| P-04 | Contracts evolve compatibly | N/A | No contract changed |
| P-05 | Every state change is recorded in the event log | N/A | No state change |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka message |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No runtime code |
| P-09 | Commands and queries stay separate | N/A | No runtime code |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No runtime code |
| P-11 | Layering and conventions | N/A | No runtime code |
| P-12 | Jackson 3 only | N/A | No Java code |
| P-13 | Errors and validation follow the framework specs | N/A | No runtime code |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | `check.py` failed before the change and passes now; the evaluation is a test |
| P-15 | Observability | N/A | No runtime code |
| P-16 | Security | PASS | No key in the diff; only the approved text went to OpenRouter; the page warns about it |
| P-17 | Simplicity and dependencies | PASS | No new dependency |
| P-18 | Modules build standalone | PASS | No build file changed |
| P-19 | Documentation follows behaviour | PASS | `updated` set on the changed pages, entry in `log.md` |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes (medium) | 1 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes (two rounds) | 7 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | NFR-009 promised recall@5 ≥ 0.90 and MRR ≥ 0.80 "over the evaluation queries", which now include the everyday queries that miss it | fixed | Description, first sentence, `metric`, table and the folder index now say golden queries with keyword search; the everyday set stays a known gap |
| F-2 | acceptance-review | The AC-3 measurement was older than the last page changes, and not recorded | fixed | Measured again on the final pages; figures under AC-3 and Automated Evidence |
| F-3 | acceptance-review | The rejected `names`/`id` experiment had no figures | fixed | Figures and the +0.02 rule added; `check.py` now tests them (failed before the fix) |
| F-4 | acceptance-review | The link to what was tried went to the baseline table | fixed | Goes to the section with the rejected experiments |
| F-5 | acceptance-review | `okf-conventions.md` said the server always leaves storyboards out of search; the default is no exclusion | fixed | Says that the start command does it |
| F-6 | acceptance-review | Items 9 and 13 were called carried out without saying what differs from the suggestion | fixed | One sentence each: no floors for semantic and hybrid search; the overview still lists storyboards |
| F-7 | acceptance-review | NFR-009 repeated dated figures, against the design | fixed | Figures removed, the link stays |
| F-8 | acceptance-review | The check for the +0.02 rule also matched "0.026" | fixed | Looks for "at least 0.02" |

## Automated Evidence

`spec verify` on 2026-12-30 at 11:03 UTC, module `oms-knowledge-base`: pass, policy check without errors or warnings. Every
command ended with exit code 0: `okf-check` (276 concepts, 0 errors, 19 warnings), its tests, `check-kb-refs` (0 findings),
`docs-check` (0 errors) and its tests. The 19 warnings are not on pages this ticket changed.

The checks of AC-1 to AC-6 are not part of `spec verify`: `check.py` needs the knowledge-server checkout and the running
server, and the measurement needs a paid provider. They ran separately on the same content.

## Follow-ups

- Suggestion 3 is the next step for everyday questions: put everyday words into descriptions and tags, then measure again.
- Relationship questions for the agent evals (the open half of suggestion 4).
- Optional, knowledge-server: after a restart, search answers with an empty list until the index is ready (about 17 seconds),
  so a caller cannot tell this from "nothing found".
- Optional, knowledge-server: `topK=abc` or a missing `path` returns 400 without a problem document.

## Verdict

Verdict: GOAL MET
