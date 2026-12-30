# Verification — SPEC-0185: Connect knowledge base pages through typed relations

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Wrong name, form or target is an error | okf-check.test.mjs#relations: names, form and targets (OMS-REL), with exit code 1 from the CLI (evidence/oms-knowledge-base-2.log) | PASS |
| AC-2 | Wrong type at either end is an error; allowed pairs pass by path and id | okf-check.test.mjs#relations: types of both ends (OMS-REL) (evidence/oms-knowledge-base-2.log) | PASS |
| AC-3 | Warning for a page without a relation, exit code 0, none for a page that is only a target | report.test.mjs#OMS-UNRELATED warns about a page without a relation (evidence/oms-knowledge-base-2.log) | PASS |
| AC-4 | Every page of the seven types, every Decision and every built Capability is connected, or exempt with a reason | kb-content.test.mjs#every page that can have a relation has one (evidence/oms-knowledge-base-2.log); one exemption, `delivery/testing.md` | PASS |
| AC-5 | `verified` is accepted, malformed entries are not | okf-check.test.mjs#verified records reviews (evidence/oms-knowledge-base-2.log) | PASS |
| AC-6 | No `verified` entry added to a page | `git diff` over `oms-knowledge-base/`: the one added `verified:` line is the example in the text of `okf-conventions.md` | PASS |
| AC-7 | The server reads the relations; capability → specification → decision | kb-content.test.mjs#a capability leads to its specification and to the decision (evidence/oms-knowledge-base-2.log); server run below | PASS |
| AC-8 | The pages describe relations, reviews and OpenRouter as they are | kb-content.test.mjs#the relation and review rules are documented (evidence/oms-knowledge-base-2.log); pages read by the acceptance review against the server's code | PASS |
| AC-9 | All checks and the retrieval evaluation pass | the five commands of `evidence/last-run.json`, all exit 0; evaluation below | PASS |

**Server run (AC-7), 2026-12-30 07:59 UTC, on the final pages.** A container of its own from the image `kb-server:latest`, embeddings off,
`capability,actors` as relation keys. Its log: "Relation graph built: 285 documents, 378 relations, 0 unresolved, 2 configured
relation keys" (213 before this ticket). `getRelatedKnowledge` on `capabilities/order-cancellation.md` with `specifies` lists
Order Lifecycle, Order Tree Handling, Command API, Message API and Order State; on `domain/concepts/order-lifecycle.md` with
`decidedBy` it lists ADR-002 and ADR-004.

**Retrieval evaluation (AC-9), same time.** `RetrievalEvalTest` of kb-server on a clean copy of its commit 126324a, keyword search:
"Queries: 52 recall@5: 1.000 MRR: 0.897 (floors 0.9 / 0.8)".

## Goal Assessment

The three parts of the goal are delivered.

1. **Relations.** 165 relations connect the pages: 84 `specifies`, 51 `decidedBy`, 30 `dependsOn`. The vocabulary is documented, and
   `okf-check` verifies name, target and types and warns about a page without a relation. The map was compared with the text of
   the pages in two review rounds.
2. **Reviews.** `verified` is accepted. That only a person adds a `human:` entry is a documented rule; no check can tell who wrote a line.
3. **Outdated pages.** The three named pages are corrected, and five more that described the old state or missed the listing endpoint.

Limits that the pages state too:
- From a capability to a decision takes two calls, because the server follows one direction per walk.
- 15 pages of other types and `delivery/testing.md` have no relation, because none fits. The testing page keeps a warning.
- The maintainer's running server shows the new relations after its next restart.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract changes |
| P-02 | Specification before code, generated models only | N/A | No contract or generated model changes |
| P-03 | Never edit generated code | N/A | No file under `build/generated*` changed |
| P-04 | Contracts evolve compatibly | N/A | No contract changes |
| P-05 | Every state change is recorded in the event log | N/A | No order state changes |
| P-06 | Kafka only through the transactional outbox | N/A | No messages change |
| P-07 | Schema changes through new Liquibase changesets | N/A | No changelog changes |
| P-08 | Concurrency and idempotency are explicit | N/A | No runtime behaviour changes |
| P-09 | Commands and queries stay separate | N/A | No runtime behaviour changes |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No runtime behaviour changes |
| P-11 | Layering and conventions | PASS | `checkRelations` has the form of its neighbours: it takes `bundle, concepts, parsed` and the reporters |
| P-12 | Jackson 3 only | N/A | No Java code |
| P-13 | Errors and validation follow the framework specs | N/A | No API errors change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each new test was seen red before its rule or page change; AC-6, AC-7 and the retrieval part of AC-9 are tool runs, as the design says |
| P-15 | Observability | N/A | No runtime code |
| P-16 | Security | PASS | No secret in the diff; `OPENROUTER_API_KEY` appears by name only, with what is sent to OpenRouter |
| P-17 | Simplicity and dependencies | PASS | No dependency or build file changed |
| P-18 | Modules build standalone | PASS | `tools/okf-check` still runs from its own package |
| P-19 | Documentation follows behaviour | PASS | The pages of design.md → Knowledge Base Updates are updated, and `tools/kb-explorer.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 2 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 5 |

The acceptance review ran twice; the second round confirmed the fixes and found nothing new.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | The checker accepted targets with `?`, `%` or `..` in a root path, which the server does not resolve | fixed | Refused; four cases added to the OMS-REL test, seen red first |
| F-2 | code-review | Core Architecture names ADR-003 but did not declare it | fixed | Added to the page and the design's map |
| F-3 | acceptance-review | The Message API specified only event publication, although it carries the commands of eight more capabilities | fixed | Eight `specifies` added |
| F-4 | acceptance-review | Observability, State Store, Order, Admin UI, Idempotence and Validation missed capabilities that they describe | fixed | Nine `specifies` added |
| F-5 | acceptance-review | The developer cockpit does not depend on the knowledge server: it has its own index | fixed | `dependsOn` removed |
| F-6 | acceptance-review | Two pages said that every type of the table gets the warning; Capability does not | fixed | Both name the seven types |
| F-7 | acceptance-review | Error Handling specified only failure recovery, although most of it is about answers to commands | fixed | Order capture added |

## Automated Evidence

`evidence/last-run.json`, 2026-12-30 08:00 UTC, module oms-knowledge-base, result pass. Policy check: 0 errors, 0 warnings.

| Command | Exit code | Result |
|---|---|---|
| `okf-check.mjs .` | 0 | 276 concepts, 0 errors, 23 warnings: 22 `OMS-DRIFT` and one `OMS-UNRELATED` |
| `npm test` in okf-check | 0 | 87 of 87 tests |
| `check-kb-refs.mjs` | 0 | 0 findings |
| `docs-check.mjs` | 0 | 0 errors |
| `npm test` in docs-check | 0 | 41 of 41 tests |

## Follow-ups

- Candidate for a `KS` ticket: a walk that changes direction, so that a capability leads to its decisions in one call.
- Of the 22 drift warnings, the commit of this ticket clears those of pages that it changes; they were compared with the changed
  sources (design.md, Decisions). The warnings of the pages it does not change stay, and those pages were not reviewed.

## Verdict

Verdict: GOAL MET
