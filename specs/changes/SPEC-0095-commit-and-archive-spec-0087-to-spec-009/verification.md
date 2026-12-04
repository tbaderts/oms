# Verification — SPEC-0095: Commit and archive SPEC-0087 to SPEC-0094

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All six checks are in `check-archive.mjs` in this folder. It was run from the repository root after
the eighth commit (`917e463`, and again after the review fixes): six PASS lines, exit 0. Before the first archive, the same script
exited 1 with AC-1 to AC-5 failing and AC-6 passing (T-1).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | The eight are archived, folders moved with their documents | `check-archive.mjs#checkArchived`: `spec list --all --json` reports all eight `archived`. No `specs/changes/SPEC-0087…0094-*` folder is left. Each `specs/archive/<dir>` holds proposal, design, tasks, verification, ticket and `evidence/last-run.json` | PASS |
| AC-2 | Exactly eight `chore(specs): archive SPEC-00nn …` commits, only `specs/` and `oms-knowledge-base/` paths | `#checkCommitSubjects`: `8738b3f..HEAD` holds 8 commits, one per id: `22253e0`, `33f781b`, `0dbd98c`, `ce965a0`, `8751d33`, `06523a8`, `ca76db6`, `917e463`. Every path is under `specs/archive/`, `specs/changes/` or `oms-knowledge-base/`, and none is under SPEC-0095 to 0111 | PASS |
| AC-3 | Each body names the goal, the shipped commit and the archive folder | `#checkCommitBodies`: every body has a `Goal:` line, names `1368243` or `8738b3f` (SPEC-0089 and 0093 also name `0ece945`, where their start-up backfill was removed), and `specs/archive/<dir>/verification.md` | PASS |
| AC-4 | History unchanged, local ahead by exactly the eight, nothing pushed | `#checkHistory`: `git merge-base --is-ancestor 8738b3f HEAD` exits 0, `origin/main` is still `8738b3f`, `rev-list --count origin/main..HEAD` is 8, all eight are archive commits. `git status -sb`: `main...origin/main [ahead 8]` | PASS |
| AC-5 | Listed pages exist, okf-check 0 errors, no drift on them | `#checkKnowledgeBase`: all 13 pages exist. `okf-check`: 211 concepts, 0 errors, 214 warnings, none `OMS-DRIFT` on the 13 pages (before: 4 drift warnings on state-store.md and message-api.md) | PASS |
| AC-6 | `spec archive` refuses a ticket that is not done | `#checkRefusesUndone`: `spec archive SPEC-0096` exits non-zero with "only done tickets can be archived". The folder's content hash is unchanged before and after | PASS |

## Goal Assessment

The goal asked for the eight tickets to be committed one per ticket and archived. By the time this
ticket ran, the code had already been committed and pushed without ticket names, in `1368243`,
`0ece945` and `8738b3f`. Rewriting those would need a force-push of `main`, which CLAUDE.md forbids.
The approved proposal therefore reads the goal as one archive commit per ticket that ties the
ticket to its shipped code. That is what was done: `git log --grep=SPEC-0089` now finds a commit
that names the ticket, its goal, the commits that shipped it and its archive folder.

What is left out, on purpose:
- The code commits themselves still don't name tickets. This can't change without rewriting
  published history.
- The eight commits are local. The maintainer reviews them and runs `git push origin main`.
- The 23 follow-ups are listed below, not filed as tickets.

The page fixes go one step beyond confirming. `message-api.md` did not describe SPEC-0094's
`notices` field on `OrderMessage`, so it was missing part of that ticket's change; it now does.
`state-store.md` had nothing untrue in it (it never described the `oms.expiry` flags that were
removed); it now names the `orders.notices` column.

## Policy Review

The diff is `git log -p 8738b3f..HEAD` plus the untracked SPEC-0095 folder. `git diff $(git
merge-base main HEAD)` is empty, because the commits are on `main`.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract file touched |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | N/A | Nothing under `build/generated*` |
| P-04 | Contracts evolve compatibly | N/A | No contract change; the page describes the existing optional `notices` field |
| P-05 | Every state change is recorded in the event log | N/A | No order state change |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka code |
| P-07 | Schema changes through new Liquibase changesets | N/A | No changelog touched |
| P-08 | Concurrency and idempotency are explicit | N/A | No order updates. Re-archiving an archived ticket fails in the tool |
| P-09 | Commands and queries stay separate | N/A | No API change |
| P-10 | State transitions go through the state machine and task pipeline | N/A | Ticket state changed only through `spec archive` |
| P-11 | Layering and conventions | PASS | Eight Conventional Commits, `chore(specs): archive SPEC-00nn <title>`, each naming its ticket, with the attribution line |
| P-12 | Jackson 3 only | N/A | No Java code |
| P-13 | Errors and validation follow the framework specs | N/A | No API errors |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | `check-archive.mjs` was written and run red (T-1) before the first archive; it proves all six ACs |
| P-15 | Observability | N/A | No runtime flow |
| P-16 | Security | PASS | Only ticket documents and two KB pages are committed (AC-2 checks the paths); no secrets, no build output |
| P-17 | Simplicity and dependencies | PASS | The script uses the Node standard library and git only |
| P-18 | Modules build standalone | N/A | No module code; `spec-tooling` verify (`node --test`) passed |
| P-19 | Documentation follows behaviour | PASS | Drift on the archived tickets' pages fixed in the SPEC-0088 commit (AC-5) |

## Independent Review

The spec-reviewer agent found the goal met (VERDICT: MET). It ran `check-archive.mjs` itself
(six PASS) and checked both page edits against changelog 026, `OrderMessage.avsc`,
`OrderNotice.avsc`, `NoticeSeverity.avsc`, `application.yml` and `application-query.yml`: both
accurate. Its five findings were all minor:

1. **Fixed.** The SPEC-0089 and SPEC-0093 bodies said "backfill fix in 0ece945", but `0ece945`
   only deletes `ExpireTimeBackfill.java` and its test (172 deletions), which is SPEC-0093's
   removal of the backfill. The commits were still local and unpushed, so both bodies were reworded
   to "its start-up backfill was removed in 0ece945 (SPEC-0093)". `origin/main` was not touched.
2. **Accepted as designed.** Under the proposal's literal AC-5 wording, drift still names some of
   these tickets' source files on pages the designs did not list. Examples: `application.yml` on
   oms-core.md, logging-and-tracing.md, NFR-007 and observability.md; `OrderMessage.avsc` on
   NFR-010. The design's narrower reading (the 13 listed pages) was flagged at the design hold and
   accepted. The residue is follow-up 24.
3. **Recorded here instead.** `evidence/` holds only the `spec verify` run, because agents may not
   write to `evidence/`. The `check-archive.mjs` output is in Acceptance Criteria Results above,
   and anyone can reproduce it with `node <this folder>/check-archive.mjs`.
4. **Resolved.** verification.md was unfinished when the reviewer read it. It is now complete,
   including the 23 follow-ups.
5. **Fixed.** `message-api.md` now lists `NoticeSeverity.avsc` among its sources, so a change to
   the enum raises drift. The fix was folded into the SPEC-0088 commit, so there are still exactly
   eight commits.

After the two fixes, `check-archive.mjs` passed again (six PASS, exit 0) and `spec verify` was re-run.

## Automated Evidence

`spec verify SPEC-0095` on 2026-12-04, after the eighth commit: policy check PASS; `spec-tooling`
`node --test` exit 0 after 22 s (`evidence/spec-tooling-1.log`). `oms-knowledge-base` has no
verify command in `specs/config.json`; its check, okf-check, runs inside AC-5. Result: PASS
(`evidence/last-run.json`).

## Follow-ups

The 23 follow-ups recorded in the eight archived verification reports, for the maintainer to decide
which become tickets. Some overlap with SPEC-0096 to SPEC-0111 or with each other, noted in the last
column.

| # | From | Follow-up | Note |
|---|---|---|---|
| 1 | SPEC-0087 | Update the `IdCell.tsx` comment in oms-ui (truncating the start still suits ULIDs) | cosmetic |
| 2 | SPEC-0087 | Optional: derive the execId's time part from the order id, not `transactTime` | |
| 3 | SPEC-0087 | Optional: refresh illustrative `ORD-…` examples in older KB pages | |
| 4 | SPEC-0088 | Optional: rename `txNr` to one name (e.g. `version`), deprecate the query API's `txNr`, relabel "Transaction Number" in the UI | breaking; deferred in the proposal |
| 5 | SPEC-0088 | `hookPreTool` in `spec.mjs` applies one autopilot ticket's early-stage edit block to the whole repo; scope it to the session's ticket or modules | same as 10 |
| 6 | SPEC-0089 | Drop `OrderMessage.tifTimestamp` in a new Avro schema version once consumers have moved off it | P-04 |
| 7 | SPEC-0089 | Consider capping a market order's `expireTime` at its client order's, with cascading expiry to children | |
| 8 | SPEC-0089 | Expire session-bound times in force at their session | depends on SPEC-0104 (trading calendar) |
| 9 | SPEC-0089 | Close the backfill race (expire time in the same transaction as the save, or a scheduled rerun) | likely obsolete: `0ece945` removed the backfill |
| 10 | SPEC-0089 | The spec hook blocks module edits across sessions while any autopilot ticket is before its plan gate | duplicate of 5 |
| 11 | SPEC-0091 | Cover `DeadLetterReader`'s 8 s default deadline in a unit test | |
| 12 | SPEC-0091 | Reuse Spring contexts across integration classes and cut second-instance start-ups | biggest remaining test-time win |
| 13 | SPEC-0091 | AC-7's 750 s and AC-6's 240 s budgets pass by 2–3 s; treat overruns as variation until 12 lands | note, not work |
| 14 | SPEC-0092 | Optional: a reset signal so an open blotter drops rows when OMS tables are cleaned | needs a new oms-core event |
| 15 | SPEC-0092 | Regenerate OpenWiki: `openwiki/services/streaming-service.md` still describes the 100-event replay | with 19 and 23 |
| 16 | SPEC-0092 | `oms-streaming-service/ANALYSIS.md` is outdated; mark it historical or delete it | |
| 17 | SPEC-0093 | SPEC-0094: structured notices and stale OpenAPI descriptions | done in SPEC-0094 |
| 18 | SPEC-0093 | A placement received exactly at a cutoff gets `expireTime = receivedAt` | not filed |
| 19 | SPEC-0093 | Changeset 025's header comment still names the removed backfill | immutable under P-07; nothing to do |
| 20 | SPEC-0093 | OpenWiki pages on expiry need regenerating | with 15 |
| 21 | SPEC-0093 | `TwoInstanceIntegrationTest#contentionLeavesNothingDeadLettered` is timing-dependent | flaky test |
| 22 | SPEC-0094 | `KafkaEventStreamProvider#convertQueryDtoToOrderDto` doesn't map `rejectReason` | predates SPEC-0094 |
| 23 | SPEC-0094 | OpenWiki pages on the order model need regenerating | with 15 |

By ticket: SPEC-0087 3, SPEC-0088 2, SPEC-0089 5, SPEC-0090 none, SPEC-0091 3, SPEC-0092 3,
SPEC-0093 5, SPEC-0094 2.

New from this ticket:
- 24. 214 okf-check warnings remain, mostly `OMS-DRIFT` on pages these eight tickets did not name
  (for example `infrastructure/observability.md` against the 2026-12-04 `application.yml`).

## Verdict

Verdict: GOAL MET
