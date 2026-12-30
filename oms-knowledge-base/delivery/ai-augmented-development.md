---
aliases: [oms-methodolgy/ai-augmented-development]
type: Methodology
title: "AI-Augmented Development"
description: "How AI agents are used in OMS development: Claude Code driven by spec tickets, the knowledge and grafana MCP servers, the skills, hooks and reviewer agent, which file configures what, and the practices that keep the results right."
tags: [ai-assisted-development, mcp, claude-code, agents]
status: stable
updated: "2026-12-30T07:50:11Z"
sources:
  - resource: "repo:CLAUDE.md"
  - resource: "repo:.claude/settings.json"
  - resource: "repo:.claude/agents/spec-reviewer.md"
  - resource: "repo:.mcp.json"
---
# AI-Augmented Development

Most OMS code is written with an AI agent, Claude Code. The agent works on a spec ticket, looks up the
domain in this knowledge base, and has its work checked by gates, tests and separate reviews. The
maintainer approves the proposal and the design, and follows the work in the developer cockpit.

This page explains the setup and why it looks like this. The rules an agent has to follow are in
`CLAUDE.md`; the process is in [Spec-Driven Development](spec-driven-development.md).

## What an AI agent works with

| Piece | Where | What it does |
|---|---|---|
| Project instructions | `CLAUDE.md` | Loaded into every session: modules, workflow, code rules, commands, git |
| Entry point for other agents | `AGENTS.md` | Points to `CLAUDE.md`; holds the OpenWiki instructions |
| Code examples and test commands | `specs/project.md` | The closest existing code to follow, per kind of change |
| Skills | `.claude/skills/spec-*` | One per workflow stage, read when a ticket enters it; `/spec-run` drives a whole ticket |
| Reviewer agent | `.claude/agents/spec-reviewer.md` | Judges a finished ticket without knowing the author's reasoning |
| Hooks | `.claude/settings.json` | Run `spec.mjs hook` before each file edit and shell command, and when the agent stops |
| MCP servers | `.mcp.json` | `knowledge` (this knowledge base) and `grafana` (metrics, logs, traces) |

VS Code reads its own list of MCP servers, `.vscode/mcp.json`. Any other MCP client can connect to
the same addresses.

## Knowledge at hand

A model knows nothing about the OMS state machine or its allocation rules, and guesses if it is not
told. The knowledge base is therefore written for agents as much as for people: typed pages, one
topic per page, and headings that a search hit can cite.

The knowledge server offers it through four tools:

| Tool | Use it for |
|---|---|
| `getKnowledgeBaseOverview` | Orientation: every page with its type, status and trust tier; `detailed=true` adds the sections |
| `searchKnowledgeBase` | Questions and exact terms alike; `repository`, `type`, `tag` and others narrow it down |
| `readKnowledgeBase` | A page, or the one section that a search hit cites |
| `getRelatedKnowledge` | The pages related to one page, by the relations declared in the front matter. From a capability it gives the specifications, and from a specification the decisions |

It has no order tools: live orders come from the [Query API](../domain/interfaces/query-api.md). How
to start the server and how its search works are in [Knowledge Server](../tools/knowledge-server.md).
When it is not running, the agent starts at the [index](../index.md) and searches the folder.

## From ticket to result

| Stage | What the agent does | What checks it |
|---|---|---|
| Proposal, design | Searches the knowledge base and the code, writes `proposal.md` and `design.md` | The gate, then the maintainer's approval |
| Plan, implement | Writes `tasks.md`, then works test-first and ticks each task when its check passes | The gate; the hooks |
| Verify | Has the diff reviewed, runs `spec verify`, traces each criterion to a test | Code review, security review where it applies, the `spec-reviewer` agent, the test suites |

The hooks hold what instructions alone do not:

- An agent cannot approve, request changes on or withdraw a ticket.
- Its edit tools cannot change generated code, a ticket's goal or its evidence. The hooks do not check which
  files a shell command writes.
- It cannot tick a task and advance the ticket in one shell line, so the progress stays visible.
- On autopilot, its edit tools cannot change the ticket's `oms-*` modules before the plan gate, and it is told
  to go on when it stops too early.

How well the reviewer finds known defects is measured by the [Reviewer Eval](reviewer-eval.md).

## Practices

- **Give the goal, not the solution.** The ticket's goal is kept word for word, and the result is
  judged against it.
- **Let someone else judge.** The author, human or agent, leans towards "done". Reviews go to an
  agent that has not seen the author's reasoning.
- **Trust runs, not claims.** A task is finished when its check has passed, and a ticket when
  `spec verify` has.
- **Follow the code where a page disagrees with it**, and correct the page. An outdated page misleads
  every later session.
- **Keep `CLAUDE.md` short.** It costs attention in every session. Details belong on a page that is
  read when needed.
- **Turn a repeated mistake into a check.** A hook, gate or test holds where another sentence in the
  instructions does not.
- **Keep secrets out** of MCP configuration, tickets and pages.

## Related

- [Spec-Driven Development](spec-driven-development.md) — stages, gates and approvals
- [Software Factory](software-factory.md) — the plan for running the workflow with less supervision
- [Knowledge Base Strategy](../semantic-layer/knowledge-base-strategy.md) — how the knowledge base is organised
- [Developer Cockpit](../tools/developer-cockpit.md) — where the maintainer follows the tickets
