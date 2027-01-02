---
type: Strategy
title: "Software Factory"
description: "The plan for running the OMS spec workflow with less and less supervision: the target picture, what is built today, the rules that hold at every stage, the missing building blocks (full-stack evidence, a branch and pull request per ticket, a runner script, an always-on host), the stages with their exit conditions, and the decisions."
tags: [software-factory, autonomy, agents, spec-driven, mission-control, process]
status: draft
updated: "2027-01-02T08:11:41Z"
generated: { by: claude-code/claude-fable-5-2, at: "2026-12-19T18:00:00Z" }
sources:
  - resource: "repo:specs/config.json"
  - resource: "repo:specs/tools/spec.mjs"
  - resource: "repo:specs/tools/reviewer-eval.mjs"
  - resource: "repo:mission-control/scripts/e2e-run.mjs"
  - resource: "repo:docker-compose.yml"
  - resource: "repo:.github/workflows/build.yml"
  - resource: "repo:.github/workflows/spec-gates.yml"
---
# Software Factory

The software factory is a plan: agents take an approved ticket to a verified, reviewable change
around the clock, and the maintainer decides what gets built and what gets merged. It is reached in
stages. No stage adds a platform or a paid service before the stage before it has shown the need.

Tickets that build a part of the factory cite this page. A ticket that departs from it changes this
page.

## Implementation status

The project is in stage 0, and stage 1 has started early ([Decisions made](#decisions-made)). This table separates what exists from what is only planned.

| Part | Status |
|---|---|
| Spec workflow with autopilot for one ticket at a time | Built ([Spec-driven development](spec-driven-development.md)) |
| Reviews of the diff before the full verification | Built (SPEC-0156) |
| Process metrics, `spec stats` | Built (SPEC-0160) |
| Reviewer evaluation | Built ([Reviewer eval](reviewer-eval.md)) |
| Build and spec-gates workflows on GitHub | Built ([CI and delivery](ci-cd.md)) |
| Queue for verification runs that share a module | Built; its ticket is blocked on tests that have not run on Windows (SPEC-0158) |
| One worktree per ticket | Pilot started, no result yet (SPEC-0159) |
| Load run shaped like the target load | Blocked: needs a machine with more memory for Docker (SPEC-0144) |
| Scenario suite on the running stack | Built ([Testing](testing.md#scenario-suite-on-the-running-stack)) |
| `stack` verify module: `spec verify` runs the scenarios | Built ([Testing](testing.md#in-spec-verify)) |
| Simulator control API | Built ([Exchange Simulator](../architecture/context/exchange-simulator.md#45-instructions-for-one-order)) |
| Fault injection | Built ([Testing](testing.md#faults)) |
| GitHub review as approval, runner, notifications, scheduled reviews | Not built |

## Target picture

1. The maintainer writes or accepts a goal. An agent turns it into a proposal and a design, and the
   maintainer approves each on GitHub, from any device.
2. A runner picks approved tickets, gives each its own worktree and branch, and starts an agent
   session that plans, implements and verifies the ticket.
3. Verification proves the change on the running stack: orders go through the real services, and the
   result is compared with the acceptance criteria. Changes to architecture or performance are also
   measured with a load run.
4. The agent opens a pull request with the evidence. The maintainer reviews and merges it.
5. Reviews of the code, the architecture and the process run on a schedule and file proposals.

The maintainer hears from the factory in three cases: an approval is needed, a ticket is blocked, and
a daily summary.

## Rules at every stage

A stage may not weaken one of these rules without a decision recorded under
[Decisions made](#decisions-made).

- **Humans decide what is built.** Agents never run `spec approve`, `spec request-changes` or
  `spec withdraw`.
- **Agents never merge.** From stage 2 on, a change reaches `main` only through a pull request that a
  human merged or, from stage 5, through a merge rule for a named ticket type. Until then the Git
  Workflow in `CLAUDE.md` applies, under which a finished ticket is pushed to `main`.
- **Done means proven.** A claim without a passing check is not evidence.
- **The ticket folder is the state.** A session that dies loses nothing but time.
- **Destructive actions on shared data need the maintainer:** deleting Docker volumes, rewriting
  history, removing files outside the ticket's scope.
- **Spending is capped.** Every unattended session has a limit on turns and time, and the runner a
  limit on sessions per day.
- **One step at a time.** A stage starts when the exit condition of the stage before it is met.

## Roles of the tools

| Tool | Role in the factory |
|---|---|
| Spec engine (`specs/tools/spec.mjs`) | The only place for workflow rules: stages, gates, approvals, verification |
| [Developer Cockpit](../tools/developer-cockpit.md) | Development: tickets, documents, approvals, knowledge base, and the API Explorer as manual console |
| [Mission Control](../tools/mission-control.md) | Testing: load runs, scenarios and fault injection |
| [Knowledge Server](../tools/knowledge-server.md) | Gives agents the specifications and decisions |
| [Observability stack](../infrastructure/observability.md) | Metrics, logs and traces that an agent can query |
| GitHub | Pull requests, review as approval, checks that need no agent |

## Building block: full-stack evidence

`spec verify` runs each module's own tests and, for a change to the order flow, mission control's scenario suite on the
running stack. Its end-to-end script for load runs (`npm run e2e`) is not a verify command. Every
later stage rests on trusting the evidence, so this block comes first.

- **Scenario suite in mission control** (built). A scenario sends commands and states the order states, events
  and executions to expect. The suite runs against the stack and exits non-zero on a failure. A ticket
  that changes what passes between two services adds its scenarios ([when to write one](testing.md#when-to-write-a-scenario)).
- **Simulator control API** (built). A scenario tells the
  [exchange simulator](../architecture/context/exchange-simulator.md#45-instructions-for-one-order) to reject, delay, partially
  fill or cancel a given order.
- **Fault injection** (built): a broker outage, a held database lock, lost, repeated or wrong messages of the venue
  ([Faults](testing.md#faults)).
- **Load runs against a baseline**, so that a ticket reports the difference it makes
  ([Load testing](../capabilities/load-testing.md)).
- **A `stack` verify module** (built) in `specs/config.json`: a failing scenario fails `spec verify`.

## Building block: branch and pull request per ticket

One checkout on `main` forces tickets that touch the same module to run one after the other.

- Each ticket gets a worktree and a branch. Verification runs that need the same heavy module already
  wait for each other across worktrees.
- A pull request carries `verification.md`. The build and spec-gates workflows already run on pull
  requests.
- A GitHub review by the maintainer counts as the approval. This needs a change to the spec engine.

## Building block: the runner

The runner is a small script without state of its own. The spec engine is the state machine, so no
orchestration platform is added. It repeats three steps:

1. Pick the next approved, unblocked ticket whose module is free.
2. Create its worktree and start a headless agent session with limits on turns and time.
3. When the session ends, read the ticket's status. Done: push the branch and open the pull request.
   Awaiting approval or blocked: notify the maintainer.

## Where the factory runs

The costs are estimates of 2026-12-19.

| Option | Cost | Use |
|---|---|---|
| The maintainer's computer, left on | none | Stages 0 to 3 |
| A small always-on PC at home | a few hundred francs, once | Stage 4: the full stack and the runner |
| A rented server with 32 GB or more | tens of euros a month | Alternative for stage 4 |
| Hosted scheduled agent tasks | within the existing subscription | Reviews, proposals, CI triage; not the stack |
| GitHub-hosted runners | within the plan's allowance | Builds, tests, a compose end-to-end job |

## Stages

| Stage | What is added | Exit condition |
|---|---|---|
| 0. Clear the open tickets | The tickets open on 2026-12-19 | None of them is open, and the worktree pilot has a written result |
| 1. Full-stack evidence | Scenario suite, simulator control API, baseline comparison, the `stack` verify module | `spec verify` fails when a scenario of the ticket fails on the running stack |
| 2. Branch and pull request | A worktree per ticket, GitHub review as approval, a compose end-to-end job in CI | Agent work reaches `main` only through a merged pull request, and `CLAUDE.md` says so |
| 3. Unattended on the maintainer's computer | The runner, notifications, the daily summary | The runner works a queue for five nights without a session started by hand |
| 4. Always-on host | The same runner on another machine; scheduled reviews | A week of operation, and the monthly cost is known |
| 5. Wider autonomy by ticket type | Named types (first chores, documentation, small fixes) merge without a human review | Decided per type, on the reviewer's measured catch rate and the rework rate |

## Decisions made

All were made on 2026-12-19, except where a row gives another date.

| Decision | State |
|---|---|
| One branch per ticket, landed through a GitHub pull request | Not in force; SPEC-0159 pilots it |
| A GitHub review by the maintainer counts as approval | Not in force; needs a spec-engine ticket |
| The open tickets come before new factory tickets | In force (stage 0), with the exception below |
| Stage 1 starts while SPEC-0144, SPEC-0158 and SPEC-0159 are open (2026-12-31). Two wait for other machines and one is a pilot; none changes the scenario suite | In force |
| The developer cockpit is for development, mission control for testing | In force |
| Automated API testing is built in mission control. The API Explorer stays in the developer cockpit as the manual console (2026-12-31; before, all API testing was to move) | In force |
| Every feature is verified end to end on the full stack | Direction; built in stage 1 |
| No orchestration platform; the spec engine and a small runner script | Direction; built in stage 3 |

## Open decisions

- **Headless sessions on the subscription.** Whether unattended sessions may use the maintainer's
  subscription, and how they count against its limits. Check the provider's terms before stage 3.
- **The host for stage 4.** Decide with the memory and running time measured in stage 3.
- **The notification channel.** GitHub notifications and email are enough to start.
- **Stack scenarios in CI.** For every pull request on GitHub's runners, or only on the factory host.
- **Who merges in stage 5.** A GitHub merge rule, or the maintainer for every pull request.
- **The tooling repositories.** Whether the runner also works `DC-` and `KS-` tickets from the start.

## Related

- [Spec-driven development](spec-driven-development.md) — the workflow the factory runs
- [CI and delivery](ci-cd.md) — what runs on GitHub, and how the stack is built
- [AI-augmented development](ai-augmented-development.md) — the agents, skills and MCP servers in use
