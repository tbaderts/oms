# Proposal — SPEC-0159: Try one worktree per ticket

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

All work happens in one checkout on `main`, so tickets that touch the same module run one after
the other.

- **One working tree is shared.** Two sessions in oms-core break each other's Gradle builds, and
  each one's new files make the other's verify evidence stale, because the evidence fingerprint
  covers every file of the ticket's modules.
- **Commits need splitting by hand.** Several tickets' changes sit in one tree, so each commit is
  built with line-level staging of shared files.
- **The ticket volume has grown.** 137 tickets went through the workflow, and 18 are open now,
  most of them in oms-core.
- **Review happens on the local diff.** CLAUDE.md asks for a commit only after the maintainer has
  reviewed the diff at the machine, which ties the review to the laptop.

The maintainer decided on 2026-12-19 to switch to one branch per ticket, landed through a GitHub
pull request, with a GitHub review counting as the review of the result. The Goal's question is
whether one git worktree per ticket makes that work in practice: each ticket with its own build
output, evidence, diff and commit, several at once. That needs a pilot, because the spec engine,
the hooks, the cockpit and the Liquibase changelog numbers all assume one tree.

If nothing is done, the oms-core lane stays serial however many sessions are available.

## What Changes

This is a spike. Its result is a pilot, a report and a recommendation.

- **A pilot on real tickets.** At least two oms-core tickets, and one ticket of another module,
  are implemented and verified at the same time, each in its own worktree on its own branch.
- **Each pilot ticket lands through its own pull request**: rebased on `main`, checks green,
  reviewed by the maintainer on GitHub, merged without a merge commit. `main` is never
  force-pushed.
- **A report** in the knowledge base that answers, from what the pilot showed, each point the Goal
  names:
  - ticket ids and `spec list` across worktrees;
  - the developer cockpit's view of tickets in other worktrees;
  - the landing order, rebase conflicts and what a rebase does to verify evidence;
  - Liquibase changelog numbers when two tickets each add one;
  - shared files (`specs/config.json`, the CI workflow, the changelog master, `log.md`);
  - disk space per worktree and the machine load of concurrent verify runs;
  - what else got in the way (hooks and session ownership, ports of Testcontainers, caches).
- **A recommendation**: adopt it or not, with the reasons.
- **If the recommendation is to adopt:** the new Git Workflow section of CLAUDE.md and the change
  of `git.branchPerTicket` are part of this ticket's change, and each engine or cockpit change the
  pilot showed to be needed is filed as a ticket.

## Scope

### In scope

- The pilot, with the helper scripts it needs.
- The report and the recommendation.
- On adoption: the Git Workflow text in CLAUDE.md, `git.branchPerTicket` in `specs/config.json`,
  and the follow-up tickets.

### Out of scope

- **Engine changes that make worktrees a first-class feature** (a `spec` command that creates the
  worktree, ticket ids that are safe across worktrees, `spec list` across worktrees). The pilot
  shows which are needed; each is a follow-up ticket.
- **Counting a GitHub review as `spec approve`** for the proposal and design gates. In the pilot
  those approvals stay as they are. The engine change is a follow-up ticket.
- **A runner that starts tickets on its own, and auto-merge.**
- **The verify queue** (SPEC-0158). The pilot measures the load without it and says whether it is
  needed.
- **Changes to the developer cockpit.** The report says what its view lacks.
- **The sibling repositories.** The pilot is in oms.

## Acceptance Criteria

- **AC-1** — Given two oms-core tickets implemented at the same time in two worktrees, when each
  runs `spec verify` and passes its verify gate, then each ticket's evidence is fresh at its own
  gate although the other worktree's files changed in the meantime.
- **AC-2** — Given the pilot tickets, when they have landed, then each is on `main` through its
  own merged pull request whose commits name the ticket, the pull request's checks passed, and
  `main` has no merge commit and was not force-pushed.
- **AC-3** — Given the report, when it is read, then it has a section for each of the seven points
  listed under What Changes, and each section states what was observed in the pilot, with the
  ticket ids, commands or figures it rests on.
- **AC-4** — Given two pilot tickets that each add a Liquibase changelog, when the second is
  rebased on the first, then the report records the clash of numbers, how it was resolved, and
  that the migration test passed after it.
- **AC-5** — Given a pilot ticket rebased on a `main` that moved, when its evidence is checked,
  then the report records whether the evidence stayed fresh and, if not, what the re-run cost in
  minutes.
- **AC-6** — Given the pilot's verify runs, when the report is read, then it states the duration
  of an oms-core verify run alone and with a second one running, whether any test timed out, and
  the disk space of one worktree after a full build.
- **AC-7** — Given the report, when its recommendation is read, then it says adopt or do not
  adopt, and names every follow-up ticket by id.
- **AC-8** — Given a recommendation to adopt, when this ticket's change is read, then CLAUDE.md's
  Git Workflow section describes the branch, worktree and pull request workflow,
  `git.branchPerTicket` matches it, and the engine's tests and the documentation check pass.
- **AC-9** — Given a recommendation not to adopt, when this ticket's change is read, then CLAUDE.md
  and `specs/config.json` are unchanged, and the report names what blocked it.
- **AC-10** — Given the knowledge-base checker, when it runs, then the report page passes.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None by this ticket. The pilot tickets bring their own changelogs |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | The maintainer's way of working: review moves from the local diff to GitHub pull requests. `.github/workflows/spec-gates.yml` already runs on pull requests. The developer cockpit's ticket view, as far as the report finds gaps |
| Knowledge base | A report under `oms-knowledge-base/delivery/`, `delivery/spec-driven-development.md`, CLAUDE.md (Git Workflow), `specs/README.md` (the `git` settings) on adoption |

## Open Questions

- [resolved] A local fast-forward, as the Goal says, or a pull request? → a pull request. The
  maintainer decided on 2026-12-19 to switch to branching with GitHub review. The pilot lands its
  tickets that way.
- [resolved] Which tickets are the pilot? → assumption: SPEC-0142 and SPEC-0143, both in oms-core
  and both with a changelog, so that the pilot meets the changelog clash, and SPEC-0151 in the
  simulator as the ticket of another module. All three need their own proposal and design
  approval first.
- [resolved] May agents create branches for the pilot? CLAUDE.md says they do not. → The approval
  of this proposal is the maintainer's permission for the pilot tickets only. The standing rule
  changes with AC-8.
- [resolved] Where are the pilot's ticket documents kept while several worktrees exist? →
  assumption: each ticket's folder is edited in its own worktree and lands with its pull request.
  The report says what that does to `spec list` and to new ticket ids.
- [deferred] Does the pull request replace the rule "commit only when the maintainer asks"? → For
  the pilot, a commit on a ticket branch is allowed without asking; nothing reaches `main` without
  the maintainer's merge. The adopted workflow text settles it for good.
