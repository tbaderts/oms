# Proposal — SPEC-0095: Commit and archive SPEC-0087 to SPEC-0094

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

SPEC-0087 to SPEC-0094 are all `done`: each has a verification verdict of PASS and an
`evidence/last-run.json`. None of them is archived, so all eight still sit in `specs/changes/`.
There, `spec list`, `spec ci`, the hooks and the developer cockpit keep counting them as active
work. The [architecture review of 2026-12-04](https://claude.ai/artifact/PaGWB58ZeF8sYfuYF2ZU4r)
(ticket 1) found their code changes uncommitted in the working tree, at risk of being lost.

That risk has since gone, though not as the goal intended. On 2026-12-04 the code was committed
and pushed to `origin/main` in two commits: `0ece945` "expire time bug fixes" and `8738b3f`
"bug fixes". Neither names a ticket, and they do not split the work one commit per ticket.
CLAUDE.md forbids force-pushing `main`, so those two commits stay as they are.

What remains is the archive half of the goal, which is still worth doing:
- the eight folders move to `specs/archive/`, so the ticket list and CI show only live work;
- each ticket gets a commit that names it, so `git log --grep=SPEC-00nn` finds every ticket.

Without this, `spec ci` re-checks eight finished tickets on every run, and nothing in history
links the shipped code to its tickets.

## What Changes

- The eight ticket folders move from `specs/changes/` to `specs/archive/`, through
  `spec archive`, one ticket at a time.
- Before archiving each ticket, the pages its design.md lists under Knowledge Base Updates are
  confirmed to hold the change (skill `spec-archive`, step 2). A page that missed its update is
  updated in that ticket's commit.
- One local commit per ticket, `chore(specs): archive SPEC-00nn <title>`. Its body names the goal,
  states that the code shipped in `0ece945` / `8738b3f`, and links `specs/archive/<dir>/`.
- The follow-ups listed in the eight verification.md files (23 in all) are collected in the final
  report, so the maintainer can decide which become tickets.
- No module code, contract, schema or configuration changes.

## Scope

### In scope

- Archiving SPEC-0087, 0088, 0089, 0090, 0091, 0092, 0093 and 0094.
- Confirming, and if needed completing, the knowledge base updates their designs named.
- One commit per archived ticket, on local `main`.

### Out of scope

- Rewriting, squashing or splitting `0ece945`, `8738b3f` or any other published commit.
- Pushing. The maintainer reviews the eight commits and pushes them (`git push origin main`).
- Creating tickets for the follow-ups. They are only listed.
- Archiving SPEC-0095 itself, or any of SPEC-0096 to SPEC-0111.
- Fixing the 198 okf-check drift warnings in general. Only pages these eight tickets name are
  touched.

## Acceptance Criteria

- **AC-1** — Given SPEC-0087 to SPEC-0094 are `done` in `specs/changes/`, when the ticket is
  implemented, then `node specs/tools/spec.mjs list --all` shows each of the eight as `archived`.
  `specs/changes/` holds no folder starting with any of their ids, and `specs/archive/` holds one
  folder for each, with its proposal.md, design.md, tasks.md, verification.md, ticket.md and
  `evidence/last-run.json`.
- **AC-2** — Given the eight archive commits are made, when
  `git log --format=%s 8738b3f..HEAD` runs, then it lists exactly eight subjects of the form
  `chore(specs): archive SPEC-00nn …`, one for each id from 0087 to 0094. Each of those commits,
  inspected with `git show --stat`, changes only paths under `specs/` and `oms-knowledge-base/`.
- **AC-3** — Given an archive commit for ticket SPEC-00nn, when its message is read, then it names
  that ticket's goal, states that the code shipped in `0ece945` or `8738b3f`, and links the
  ticket's `specs/archive/` folder.
- **AC-4** — Given the eight archive commits are made, when `git status -sb` runs, then local
  `main` is ahead of `origin/main` by exactly those commits. No commit before them has changed,
  so `git merge-base --is-ancestor 8738b3f HEAD` succeeds, and nothing was pushed.
- **AC-5** — Given a ticket's design.md lists pages under Knowledge Base Updates, when the
  archive is done, then each listed page exists. `node tools/okf-check/okf-check.mjs
  oms-knowledge-base` reports 0 errors, and no `OMS-DRIFT` warning names any source file listed in
  those ticket designs.
- **AC-6** — Given a ticket that is not `done` (for example SPEC-0096), when `spec archive` is run
  on it, then the command fails with "only done tickets can be archived" and the folder stays
  where it is. This guards against archiving the wrong ticket by mistake.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling (ticket folders), oms-knowledge-base (only if a listed page missed its update) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none. The developer cockpit stops listing the eight as active |
| Knowledge base | possibly the pages named in the eight designs' Knowledge Base Updates, only where one was missed |

## Open Questions

- [resolved] The goal asks for one commit per ticket, but the code is already committed and
  pushed in two commits. Should published history be rewritten? → assumption: no. CLAUDE.md
  forbids force-pushing `main`. "One commit per ticket" is met by one archive commit per ticket
  whose message ties it to the shipped code (AC-2, AC-3). **Please confirm at approval.** If you
  want a different reading, reject the proposal and say which.
- [resolved] Should the eight commits be pushed? → assumption: no. They stay local for the
  maintainer to review and push, as CLAUDE.md asks. Cheap to change: one `git push`.
- [resolved] The developer cockpit can lock ticket folders and make the move fail with EPERM. →
  assumption: the cockpit is closed during implementation. On EPERM the ticket blocks and asks
  for it to be closed.
- [deferred] Which of the 23 follow-ups become tickets → listed in the final report, and the
  maintainer decides. Nothing is lost by deferring, because the archive keeps verification.md.
