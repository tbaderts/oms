---
type: Methodology
title: "Spec-Driven Development"
description: "How a change goes from intent to verified result in the OMS: spec tickets with proposal, design, plan, implement and verify stages, gates run by specs/tools/spec.mjs, human approvals, autopilot, and where the developer cockpit fits."
tags: [process, spec-driven, workflow, gates, agents]
status: stable
updated: "2027-01-01T08:55:00Z"
sources:
  - resource: "repo:specs/README.md"
  - resource: "repo:specs/config.json"
  - resource: "repo:specs/policies/architecture-policies.md"
  - resource: "repo:specs/tools/spec.mjs"
---
# Spec-Driven Development

Every non-trivial change to the OMS is a **spec ticket** in `specs/changes/`. The ticket fixes the
goal in the requester's words; everything after it is judged against that goal. The full process
is in `specs/README.md`; this page is the overview.

## Stages and gates

| Stage | Document | What it fixes | Gate |
|---|---|---|---|
| Proposal | `proposal.md` | Why, what changes, scope, testable acceptance criteria (AC-n) | Human approval (default) |
| Design | `design.md` | How: contracts, persistence, events, state machine, decisions, test per AC, a ruling on every architecture policy | Human approval (default) |
| Plan | `tasks.md` | Ordered, test-first tasks, each tracing to ACs with its own verify command | Automatic |
| Implement | code + ticked tasks | Red, green, tick only when the task's verify passes | Policy rules on the diff |
| Verify | `verification.md` | Reviews of the diff, evidence per AC, policy compliance, a verdict | Automatic |

The verify stage starts with the reviews of the finished diff: a code review, a security review when
the diff touches a security-relevant path (`reviews.securityPaths` in `specs/config.json`), and the
acceptance review by the `spec-reviewer` agent. Only when every finding is fixed or rejected with a
reason does the full `spec verify` run follow, so a finding no longer costs a second full run
(SPEC-0156). The gate checks the record of the reviews in `verification.md`. How many known defects the
`spec-reviewer` finds is measured by the [Reviewer Eval](reviewer-eval.md) (SPEC-0161).

`node specs/tools/spec.mjs` runs the gates (`advance`, `verify`, `check`). A verification takes a
while, and a running one can be followed with `spec status`: it shows the step, the command that is
running, its elapsed and its usual time, and the review step the agent is on (SPEC-0154). The
developer cockpit shows the same. Evidence is kept per module, so a second
`spec verify` after a review fix re-runs only the modules that changed and their consumers, and
runs independent modules side by side; the Gradle modules take turns (SPEC-0155). Several sessions can
start `spec verify` at any time: a run waits in a queue for a module that another run is using in the same
checkout, for any Gradle module while another run uses one (they share a `lock`), and for oms-core, marked `heavy`, in any worktree (SPEC-0158).

A ticket that changes a service of the order flow, its contracts or mission-control also gets the module `stack`: it starts
the services it needs, runs the [scenarios](testing.md#in-spec-verify) on them and stops them again. It waits for the tests
of those modules. mission-control and `stack` share the Gradle modules' `lock`, so that none of them runs beside it in the same
checkout. `stack` is also `heavy`, because the containers exist once per machine.

`node specs/tools/spec.mjs stats` shows how the workflow performs: lead time per stage, time awaiting approval,
verify runs, reopens and blocks by cause, and how long the verify commands take (SPEC-0160). Compare a period
before a change to a skill or to the engine with one after it (`--since`, `--until`); `specs/README.md` defines
each figure.

The
[architecture policies](../architecture/index.md) P-01 to P-19 in
`specs/policies/architecture-policies.md` are what designs and verifications are judged by; their
machine-checkable part is `specs/policies/rules.json`.

The proposal and the design each stop for the requester once their gate passes (SPEC-0153). Only
humans answer that stop: `spec approve` moves the ticket on, and `spec request-changes` sends the
stage back to its author with feedback, without touching earlier approvals. A design that declares
a policy exception needs approval whatever the configuration says.

## Working with agents

- Claude Code skills drive each stage: `/spec-new`, `/spec-propose`, `/spec-design`, `/spec-plan`,
  `/spec-implement`, `/spec-verify`, `/spec-archive`, and `/spec-run` for autopilot.
- Autopilot runs stage after stage and stops at human gates or when blocked. On autopilot, hooks stop the
  agent from editing the ticket's `oms-*` modules before the plan passes (not `oms-knowledge-base` or
  `mission-control`), and from editing policies, templates, the engine or its configuration. In every session,
  on autopilot or not, they refuse edits of generated code, `ticket.md` and `evidence/`, contract files in a
  module other than `oms-contracts`, and approving, requesting changes or withdrawing.
  The path rules see only the edit tools: a shell command that writes such a file is not stopped. The hooks are
  registered in the repository's `.claude/settings.json`, so every Claude Code session in the repository runs
  them (SPEC-0081).
- Progress is meant to be followed live: agents tick each task as soon as its check passes. The hook refuses a shell
  line that ticks a box in `tasks.md` and runs `spec advance`, on autopilot or not (SPEC-0177).
- A ticket on autopilot has an owning session: the session that ran `/spec-run` for it. The hook
  that keeps an agent going until the ticket is done, and the block on code before the plan passes,
  act on that session and its subagents only, so several sessions can each drive a ticket in one
  checkout (SPEC-0157). `/spec-run` in another session takes the ticket over. A ticket whose
  autopilot was switched on from a terminal or the developer cockpit has no owning session. Its block
  on code then holds every session, and it keeps every session going that has no ticket of its own.
  `spec status` shows which case applies.
- The block on policies, templates, the engine and its configuration holds every session while any
  ticket is on autopilot and not blocked.
- The [knowledge server](../tools/knowledge-server.md) gives agents the specifications and
  capabilities to design against; designs cite the [capabilities](../capabilities/index.md) and
  update the knowledge base in the same ticket (policy P-19).

## In the developer cockpit

The [Developer Cockpit](../tools/developer-cockpit.md) lists tickets by stage, shows and edits
their documents, runs gates and approvals, and shows the capability catalogue the tickets change.
It is a generic tool with its own repository (SPEC-0076); it finds this workflow through
`specs.cli: specs/tools/spec.mjs` in the repository's `cockpit.yaml` and only calls that CLI, so
the workflow rules stay here.

## Tickets in several repositories

The OMS's tooling lives in two more repositories, `developer-cockpit` and `knowledge-server`.
Each runs the same workflow with its own tickets (SPEC-0086). A change is ticketed where its code
lives:
- `SPEC-nnnn` here, `DC-nnnn` in developer-cockpit, `KS-nnnn` in knowledge-server;
- each repository has its own architecture policies, its own `specs/project.md` guide for the
  agents, and gates that check its own diff.

The engine (`specs/tools/spec.mjs`, templates, skills, hooks) is maintained here and copied out
with `spec install <repo>`. `spec install <repo> --check` reports a copy that has drifted. What is
OMS-specific is data: `specs/config.json` (ticket prefix, modules, the P-01/P-03 hook rules) and
`specs/project.md`. In the cockpit, the workspace selector in the status bar switches between the
three repositories.

## Git

Work happens on `main` while there is one maintainer; tickets do not create branches
(`git.branchPerTicket: false`). There is no commit per task: a finished ticket is one commit, pushed
to `main`. See `CLAUDE.md` for the commit conventions.
