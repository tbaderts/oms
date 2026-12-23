---
type: Strategy
title: "Software Factory"
description: "The plan for running the OMS spec workflow with less and less supervision: the target picture, the rules that hold at every stage, the building blocks (full-stack evidence, branch and pull request per ticket, a runner script, an always-on host), the stages with their exit conditions, and the decisions made and still open."
tags: [software-factory, autonomy, agents, spec-driven, mission-control, process]
status: draft
updated: "2026-12-19T18:00:00Z"
generated: { by: claude-code/claude-fable-5-2, at: "2026-12-19T18:00:00Z" }
sources:
  - resource: "repo:specs/config.json"
  - resource: "repo:specs/tools/spec.mjs"
  - resource: "repo:mission-control/scripts/e2e-run.mjs"
  - resource: "repo:docker-compose.yml"
  - resource: "repo:.github/workflows/build.yml"
  - resource: "repo:.github/workflows/spec-gates.yml"
---
# Software Factory

> **Implementation status (2026-12-19).** This page is a plan. What exists today is the spec
> workflow with autopilot for one ticket at a time
> ([Spec-Driven Development](spec-driven-development.md)), module-level verification, the build and
> spec-gates workflows on GitHub ([CI/CD](ci-cd.md)), and mission control as a load-test tool.
> Nothing in the sections "Building blocks" and "Stages" from stage 1 on is built. Each part is
> built through its own spec ticket, and this page is updated when a stage is reached.

The software factory is the OMS development cycle run by agents from an approved ticket to a
verified, reviewable change, around the clock, with the maintainer deciding what gets built and
what gets merged. It is reached in stages. No stage adds a new platform or a paid service before
the stage before it has shown that it is needed.

Tickets that build a part of the factory cite this page, the way designs cite the architecture
policies. A ticket that departs from it changes this page in the same ticket.

## Target picture

1. The maintainer writes or accepts a goal. An agent turns it into a proposal and a design, and the
   maintainer approves each on GitHub, from any device.
2. A runner picks approved tickets, gives each its own worktree and branch, and starts an agent
   session that plans, implements and verifies the ticket.
3. Verification proves the change on the running stack: orders go through the real services, and
   the result is compared with what the ticket's acceptance criteria expect. Changes to architecture
   or performance are also measured with a load run and the LGTM stack.
4. The agent opens a pull request with the evidence. The maintainer reviews and merges it.
5. Reviews of the code, the architecture and the process run on a schedule and file new proposals,
   so the system and the factory itself keep improving.

The maintainer hears from the factory in three cases: an approval is needed, a ticket is blocked,
and a daily summary of what was done.

## Rules at every stage

These hold from today to the last stage. A stage may not weaken one without a decision recorded
under [Decisions made](#decisions-made).

- **Humans decide what is built.** Proposal and design approvals belong to the maintainer. Agents
  never run `spec approve`, `spec request-changes` or `spec withdraw`.
- **Agents never merge and never push to `main`.** A change reaches `main` through a pull request
  that a human merged, or, from stage 5, through a merge rule the maintainer has set for a named
  ticket type.
- **Done means proven.** A ticket is done when its evidence shows every acceptance criterion met.
  A claim without a passing check is not evidence.
- **The ticket folder is the state.** Everything a session needs to continue is in the ticket's
  documents, its evidence and git. A session that dies loses nothing but time.
- **Destructive actions on shared data need the maintainer.** Deleting Docker volumes, rewriting
  history and removing files outside the ticket's scope are never done unattended.
- **Spending is capped.** Every unattended session has a limit on turns and running time, and the
  runner has a limit on sessions per day.
- **One step at a time.** A stage starts when the exit condition of the stage before it is met.

## Roles of the tools

| Tool | Role in the factory | Direction |
|---|---|---|
| Spec engine (`specs/tools/spec.mjs`) | The state machine: stages, gates, approvals, verification | Stays the only place workflow rules live |
| [Developer Cockpit](../tools/developer-cockpit.md) | Development-centric: tickets, documents, approvals, knowledge base | Gives up API testing to mission control |
| [Mission Control](../tools/mission-control.md) | Test-centric: load runs today; scenarios, API testing and fault injection to come | Becomes the tool that produces full-stack evidence |
| [Knowledge Server](../tools/knowledge-server.md) | Gives agents the specifications, decisions and code wiki | Keeps pace with the knowledge base |
| LGTM stack ([Observability](../infrastructure/observability.md)) | Measurements an agent can query: metrics, logs, traces | Read by verification and by load-run reports |
| GitHub | Pull requests, review as approval, checks that need no agent | Becomes the approval channel |

## Building blocks

### Full-stack evidence

Today `spec verify` runs each module's own tests (`modules` in `specs/config.json`); nothing starts
the stack and drives an order through it. Mission control has an end-to-end script
(`npm run e2e`), but it is not a verify command. Every later stage rests on trusting the evidence,
so this block comes first.

- **Scenario suite in mission control.** A scenario is a list of commands to send and the order
  states, events and executions to expect. The suite runs against the running stack, writes a JSON
  result and exits non-zero on a failure. Scenarios are files in the repository, and a ticket that
  adds a feature adds or changes its scenarios.
- **Simulator control API.** The exchange simulator has no control interface today. A REST
  interface lets a scenario tell it to reject, delay, partially fill or cancel a given order.
- **Fault injection.** Mission control can cause a broker outage, a slow or refusing venue, a held
  database lock and slow responses, so scenarios cover the unhappy paths.
- **Load runs against a baseline.** A load run is compared with a stored earlier run, and a ticket
  that changes architecture or performance reports the difference. SPEC-0144 adds the run shape and
  the figures read from the LGTM stack.
- **A `stack` verify module.** The suite is registered in `specs/config.json`, so a failing
  scenario fails `spec verify` like a failing unit test.

### Isolation: branch and pull request per ticket

One checkout on `main` forces tickets that touch the same module to run one after the other.

- One worktree and one branch per ticket (pilot: SPEC-0159), with verify runs that share a build
  lock queued across worktrees (SPEC-0158).
- A pull request per ticket carries `verification.md`. The build and spec-gates workflows already
  run on pull requests.
- A review by the maintainer on GitHub counts as the approval the workflow asks for. This needs a
  change to the spec engine; the ticket is not filed yet.

### The runner

No orchestration platform is added. The spec engine is the state machine and the ticket folders
are the durable state. The missing part is a small stateless script that repeats three steps:

1. Read the ticket list and pick the next approved, unblocked ticket whose module is free.
2. Create its worktree and start a headless agent session on it, with the limits on turns and time.
3. When the session ends, read the ticket's status. Done: push the branch and open the pull
   request. Awaiting approval or blocked: notify the maintainer.

The runner holds no state of its own. Stopping it and starting it again continues where the
tickets stand.

### Measuring the factory

- **Process metrics** (SPEC-0160): time per stage, time waiting for a human, rework, verify runs.
  They show where the next limit is.
- **Reviewer evaluation** (SPEC-0161): how many seeded defects the independent reviewer catches.
  Wider autonomy in stage 5 depends on this number.
- **Scheduled reviews.** An architecture review like the ones under
  [assessments](../architecture/assessments/index.md) runs on a schedule and files proposals. A
  nightly check reads failed CI runs and files or updates tickets.

### Where it runs

| Option | Cost (estimates of 2026-12-19) | Use |
|---|---|---|
| The maintainer's laptop, left on | none | Stages 0 to 3. The stack of 20 containers uses about 7 GiB of memory |
| A small always-on PC at home | a few hundred francs, once | Stage 4: the full stack and the runner |
| A rented server with 32 GB or more | tens of euros a month | Stage 4 alternative; fits a one-month trial before buying hardware |
| Hosted scheduled agent tasks | within the existing subscription | Paper work only: reviews, proposals, CI triage. Not the stack |
| GitHub-hosted runners | within the GitHub plan's allowance | Checks that need no agent: builds, tests, a compose end-to-end job |

## Stages

| Stage | What is added | Exit condition |
|---|---|---|
| 0. Clear the open tickets | The tickets open on 2026-12-19, among them the tooling tickets SPEC-0156, SPEC-0158, SPEC-0159, SPEC-0160 and SPEC-0161 | No ticket older than this page is open; the worktree pilot has a written result |
| 1. Full-stack evidence | Scenario suite, simulator control API, baseline comparison, the `stack` verify module | A ticket's `spec verify` fails when one of its scenarios fails on the running stack |
| 2. Branch and pull request | Worktree per ticket for all tickets, GitHub review as approval, a compose end-to-end job in CI | No agent work reaches `main` except through a merged pull request; CLAUDE.md's Git Workflow says so |
| 3. Unattended on the laptop | The runner, notifications, the daily summary | The runner works a queue of approved tickets for five nights without a session started by hand, and `spec stats` reports the result |
| 4. Always-on host | The same runner on a machine that is always on; scheduled reviews | A week of operation without the laptop; the monthly cost is known |
| 5. Wider autonomy by ticket type | Named ticket types (first candidates: chores, documentation, small fixes) merge on green evidence without a human review | Decided per type by the maintainer, on the reviewer's measured catch rate and the rework rate |

Stage 0 and the scenario part of stage 1 need nothing but the laptop. Stage 4 is the first that
can cost money.

## Product work the factory carries first

The features the maintainer asked for on 2026-12-19, in the order that helps the factory most.
Each becomes its own ticket; the capability pages say what is built today.

1. **Request logging that can be replayed.** Incoming commands logged as JSON, with state changes
   and audit evidence. Replayable logs become scenario inputs. SPEC-0141 and SPEC-0146 cover part
   of it.
2. **Cancel and replace as a conversation**, following the FIX protocol, in oms-ui and the backend
   ([Order Cancellation](../capabilities/order-cancellation.md),
   [Order Replace](../capabilities/order-replace.md)). The simulator control API comes with it,
   because a scenario needs the venue to refuse a request.
3. **Order trees** with a client leg and a market leg, then **event rippling** through a tree
   (cancel, replace, reject); see [Order Grouping](../capabilities/order-grouping.md).
4. **Fault injection** in mission control.
5. **API testing moves** from the developer cockpit's API Explorer to mission control. It tidies
   the roles of the two tools and enables nothing else, so it comes last.

## Decisions made

| Date | Decision | State |
|---|---|---|
| 2026-12-19 | One branch per ticket, landed through a GitHub pull request | Not in force. SPEC-0159 pilots it; until it lands, CLAUDE.md's Git Workflow applies |
| 2026-12-19 | A GitHub review by the maintainer counts as approval | Not in force. Needs a spec-engine ticket |
| 2026-12-19 | The open tickets come before new factory tickets | In force (stage 0) |
| 2026-12-19 | The developer cockpit is development-centric and mission control is test-centric | Direction; the API Explorer move is not ticketed |
| 2026-12-19 | Every ticket's feature is verified end to end on the full stack; architecture and performance changes are measured with mission control and the LGTM stack | Direction; built in stage 1 |
| 2026-12-19 | No orchestration platform; the spec engine plus a small runner script | Direction; built in stage 3 |

## Open decisions

- **Headless sessions on the subscription.** Whether unattended `claude -p` sessions may run on the
  maintainer's subscription login and how they count against its limits. The terms changed during
  2026; check the provider's current terms before stage 3.
- **The host for stage 4.** A PC at home or a rented server. Decide with the memory and running
  time measured in stage 3.
- **The notification channel.** GitHub notifications and email are enough to start. A chat front
  end is an option once one is available to the maintainer.
- **Stack scenarios in CI.** Whether the compose end-to-end job runs on GitHub-hosted runners for
  every pull request, or only on the factory host.
- **Who merges in stage 5.** A GitHub merge rule on required checks, or the maintainer for every
  pull request.
- **The tooling repositories.** Whether the runner also works `DC-` and `KS-` tickets from the
  start, or the OMS repository only.

## Related

- [Spec-Driven Development](spec-driven-development.md) — the workflow the factory runs
- [Continuous Integration and Delivery](ci-cd.md) — what runs on GitHub today
- [AI-Augmented Development](ai-augmented-development.md) — the agents, skills and MCP servers in use
- [Release and Deploy](release-and-deploy.md) — how the stack is built and run
