---
id: SPEC-0159
title: Try one worktree per ticket
type: spike
status: implement
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0159 — Try one worktree per ticket

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I would like to be able to run more in parallel; now I do many things sequentially to avoid conflicts or clashes. Find out whether implementing and verifying each ticket in its own git worktree, on a short-lived local branch that is rebased and fast-forwarded onto main, lets several oms-core tickets run at once with their own build output, evidence, diff and commit. Pilot it on two or three tickets and report what it needs (ticket ids and spec list across worktrees, the cockpit view, landing order, Liquibase changelog numbers and shared files, disk space and machine load) and whether to adopt it, including the change to the Git Workflow in CLAUDE.md.

## Log

- 2026-12-17 created
- 2026-12-19 14:03 — Maintainer decision 2026-12-19: switch to a branch per ticket, landed through a GitHub pull request; a GitHub review by the maintainer counts as the review of the result. The pilot lands its tickets that way instead of a local fast-forward.
- 2026-12-19 14:10 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:23 — proposal approved by Toni Badertscher
- 2026-12-19 14:23 — proposal → design
- 2026-12-19 14:30 — design gate passed; awaiting human approval
- 2026-12-19 14:35 — design approved by Toni Badertscher
- 2026-12-19 14:35 — design → plan
- 2026-12-19 14:48 — plan → implement
- 2026-12-26 09:43 — SPEC-0156 decided that spec advance has no --base option (an agent could choose a base that hides a security-relevant change), and a test pins it. The design relies on 'spec advance --base origin/main' (lines 19 and 99); it never worked before either. To be settled when this ticket is picked up.
