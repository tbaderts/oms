# Design — SPEC-0095: Commit and archive SPEC-0087 to SPEC-0094

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Ticket state.** SPEC-0087 to SPEC-0094 are `done`. Each verification.md has a PASS verdict
  and an `evidence/last-run.json`. Their folders are tracked in git: they were committed in
  `1368243` (SPEC-0087 to 0091) and `8738b3f` (SPEC-0092 to 0094). The code they describe shipped in
  `1368243`, `0ece945` and `8738b3f`, all pushed to `origin/main`.
- **How archiving works.** `cmdArchive` in `specs/tools/spec.mjs` (around line 882) refuses any
  ticket that is not `done`. For a done ticket it:
  - sets `autopilot: false` and appends `archived` to the ticket log;
  - deletes `evidence/*.log` and `.autopilot.json` (`moveToArchive`);
  - renames the folder to `specs/archive/<same dir name>` with `fs.renameSync`.

  Git therefore sees a rename, plus a change to ticket.md and possibly deleted log files.
- **Closest example.** `e8f56ea chore(specs): archive done tickets SPEC-0018 to SPEC-0082`
  archived 65 tickets in one commit. This ticket follows the same mechanics, but with one commit
  per ticket, as the approved proposal says.
- **Knowledge base pages these designs name**, all of which exist:
  - SPEC-0087: `domain/model/execution.md`, `domain/model/order.md`.
  - SPEC-0088: `architecture/concepts/state-store.md`, `domain/interfaces/message-api.md`,
    `domain/model/glossary.md`, `domain/model/order.md`, plus `CLAUDE.md` outside the knowledge base.
  - SPEC-0089: `capabilities/order-expiry-and-close.md`, `domain/concepts/order-lifecycle.md`,
    `domain/interfaces/message-api.md`, `domain/model/domain-model.md`, `domain/model/order.md`.
  - SPEC-0090: `ui/order-entry.md`.
  - SPEC-0091: `delivery/testing.md`, plus `CLAUDE.md`, `oms-core/README.md` and
    `specs/project.md`.
  - SPEC-0092: `architecture/context/streaming-service.md`, `capabilities/real-time-streaming.md`.
  - SPEC-0093: `capabilities/order-expiry-and-close.md`, `delivery/testing.md`,
    `domain/concepts/order-lifecycle.md`, `domain/model/order.md`, `ui/order-entry.md`.
  - SPEC-0094: `capabilities/functional-requirements/FR-012-expose-reject-reason.md`,
    `capabilities/order-expiry-and-close.md`, `domain/concepts/order-lifecycle.md`,
    `domain/model/domain-model.md`, `domain/model/order.md`.
- **okf-check today** reports 0 errors and 218 warnings. Four `OMS-DRIFT` warnings fall on two of
  the pages above:
  - `architecture/concepts/state-store.md`: its sources `db.changelog-master.yaml` and
    `application-query.yml` were committed on 2026-12-04, after the page.
  - `domain/interfaces/message-api.md`: its sources `application.yml` and `OrderMessage.avsc` were
    committed on 2026-12-04, after the page.

## Approach

Each ticket is archived and committed on its own, in id order: SPEC-0087 first, SPEC-0094 last.
For each ticket:

1. `spec status <id>` must show `done`.
2. Check its Knowledge Base Updates. Each listed page exists (already confirmed above). For each
   `OMS-DRIFT` warning on a listed page:
   - read the page against `git diff <page's last commit>..HEAD -- <source>`;
   - correct any statement the source change made untrue;
   - bump the page's `updated` front-matter field.

   A page listed by several tickets is fixed in the commit of the lowest id. In practice, both
   drifting pages go into SPEC-0088's commit.
3. `node specs/tools/spec.mjs archive <id>`.
4. Stage only that ticket's paths and any page fixed in step 2:
   `git add -A specs/changes/<dir> specs/archive/<dir> <fixed pages>`. Never use `git add .`:
   SPEC-0095 to SPEC-0111 are untracked and must stay out.
5. Commit with the message below. Do not push.

Commit message, one per ticket:

```
chore(specs): archive SPEC-00nn <ticket title>

Goal: <first sentence of the ticket's Goal>
Code shipped in <commit(s) holding its folder or code: 1368243 | 0ece945 | 8738b3f>.
Verification: PASS (specs/archive/<dir>/verification.md).
Archived by SPEC-0095.

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
```

A ticket's code commit is the one that first added its folder to git. That is `1368243` for
SPEC-0087 to 0091; their later fixes went into `0ece945`. For SPEC-0092 to 0094 it is `8738b3f`.
Both commits are named where both apply.

| Proposal: What Changes | Where it happens |
|---|---|
| Folders move to `specs/archive/` | step 3, `spec archive` |
| Knowledge base updates confirmed or completed | step 2 |
| One commit per ticket naming it and the shipped code | steps 4 and 5 |
| Follow-ups collected for the maintainer | the verification report: a table of the 23 follow-ups by ticket |
| No module code changes | step 4 stages only `specs/` and `oms-knowledge-base/` paths |

## Contract Changes

None. No OpenAPI or Avro file is touched.

## Data & Persistence

None. No entity, table or changelog changes.

## Events & Messaging

None. No events, outbox rows or topics are involved.

## Domain, State & Orchestration

None for the OMS. The only state that changes is ticket status, which goes from `done` to
archived through `spec archive`, the tool's own transition. The tool refuses tickets that are not
done (AC-6).

## Alternatives & Decisions

- **One archive commit per ticket**, rather than one commit for all eight like `e8f56ea`. The
  approved proposal reads the goal's "one commit per ticket" this way, because the code commits
  are already published. Rejected: a single commit, which is simpler but misses the goal's wording;
  and rewriting `0ece945` and `8738b3f`, which would need a force-push of `main` (CLAUDE.md
  forbids it).
- **Fix drifting pages only where an eight-ticket design names them.** Rejected: clearing all 218
  warnings, which is out of scope.
- **AC-5 reading.** The proposal says no `OMS-DRIFT` warning may name "any source file listed in
  those ticket designs". This design checks it as: no `OMS-DRIFT` warning on any knowledge base
  page those designs list. The pages are what the designs commit to keeping current; the designs
  list source files only loosely, as prose. Flagged for review at the design hold.
- **Checks as a script, not a JUnit test.** The ACs are about git history and folders, so a Node
  script in the ticket folder checks them: `check-archive.mjs`. It is not shipped code and runs
  only at verify. This adds no dependencies, only Node's standard library and `git`.

## Risks & Mitigations

- **The developer cockpit locks a folder**, and `renameSync` fails with EPERM. Close the cockpit
  first. On EPERM, `cmdArchive` has already saved the archived log line to ticket.md, so revert it
  with `git checkout -- specs/changes/<dir>/ticket.md`, then block and ask for the cockpit to be
  closed.
- **Untracked ticket folders get committed by accident.** Stage explicit paths only.
  `check-archive.mjs` asserts that every commit touches only `specs/` and `oms-knowledge-base/`
  paths, and that SPEC-0095 to 0111 are absent from all eight.
- **A peer session changes the tree mid-run.** Check that `git status` is clean, apart from the
  untracked ticket folders, before each commit. Stop if anything else appears.
- **A drift fix changes the meaning of a page.** Fixes only restate what the source now does, in
  the commit of the ticket that owns the page, so they are visible at review before push.

## Test Strategy

All checks are in `specs/changes/SPEC-0095-commit-and-archive-spec-0087-to-spec-009/check-archive.mjs`.
It runs with `node <path>` from the repository root, exits 1 on any failure, and prints one PASS or
FAIL line per AC.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | e2e | check-archive.mjs#checkArchived | `spec list --all --json` reports the eight as archived. No `specs/changes/SPEC-008[7-9]*` or `SPEC-009[0-4]*` folder exists. Each `specs/archive/<dir>` holds the five documents and `evidence/last-run.json` |
| AC-2 | e2e | check-archive.mjs#checkCommitSubjects | `git log --format=%s 8738b3f..HEAD` has exactly eight subjects matching `^chore\(specs\): archive SPEC-00(8[7-9]\|9[0-4]) `, one per id. `git show --name-only` of each lists only `specs/` and `oms-knowledge-base/` paths, and none under SPEC-0095 to 0111 |
| AC-3 | e2e | check-archive.mjs#checkCommitBodies | Each body contains `Goal:`, names `0ece945`, `8738b3f` or `1368243`, and contains `specs/archive/<that ticket's dir>` |
| AC-4 | e2e | check-archive.mjs#checkHistory | `git merge-base --is-ancestor 8738b3f HEAD` exits 0. `git rev-list --count origin/main..HEAD` equals 8 and `origin/main..HEAD` holds exactly the eight archive commits |
| AC-5 | e2e | check-archive.mjs#checkKnowledgeBase | `okf-check.mjs oms-knowledge-base` reports 0 errors. None of its `OMS-DRIFT` lines names any of the 13 knowledge base pages listed in Context |
| AC-6 | e2e | check-archive.mjs#checkRefusesUndone | `spec archive SPEC-0096` exits non-zero with "only done tickets can be archived", and the SPEC-0096 folder is still in `specs/changes/`, unchanged by `git status` |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is touched |
| P-02 | Specification before code, generated models only | n/a | No API or message change |
| P-03 | Never edit generated code | n/a | Nothing under `build/generated*` is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract change |
| P-05 | Every state change is recorded in the event log | n/a | No order state changes |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka code |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No order updates or commands. Archiving the same ticket twice fails in the tool ("no match" in changes) |
| P-09 | Commands and queries stay separate | n/a | No API change |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state change; ticket state changes only through `spec archive` |
| P-11 | Layering and conventions | comply | Commits follow the Conventional Commits rule in CLAUDE.md, `chore(specs): …` with the ticket named; archiving uses the tool, as `e8f56ea` did |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No API errors |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | `check-archive.mjs` is written before the first archive and proves each AC (Test Strategy) |
| P-15 | Observability | n/a | No runtime flow |
| P-16 | Security | comply | Staged paths are checked to be ticket documents and knowledge base pages only; no secrets |
| P-17 | Simplicity and dependencies | comply | No new dependency: Node standard library and git only |
| P-18 | Modules build standalone | n/a | No module code changes; `oms-knowledge-base` verify is okf-check, run by AC-5 |
| P-19 | Documentation follows behaviour | comply | The archived tickets' Knowledge Base Updates are confirmed and drift on their pages is fixed (AC-5) |

## Knowledge Base Updates

- `architecture/concepts/state-store.md`: check against the 2026-12-04 changes to
  `db.changelog-master.yaml` (changelog `026-order-notices`) and `application-query.yml`; correct
  any statement now untrue, and bump `updated`.
- `domain/interfaces/message-api.md`: check against the 2026-12-04 changes to
  `OrderMessage.avsc` and `application.yml`; correct any statement now untrue, and bump `updated`.

Both go into the SPEC-0088 archive commit. No other page changes.
