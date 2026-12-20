---
id: SPEC-0153
title: Ask for design approval and allow requesting changes
type: feature
status: done
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0153 — Ask for design approval and allow requesting changes

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Design review shows as blocked, which is misleading. Ask for approval of the design like on the proposal: the ticket stops after the design gate as awaiting approval instead of being blocked by the agent. Give the requester a way to send a stage back with feedback (request changes) without the unblock-plus-note workaround. From the spec process analysis of 2026-12-17: 56 of 57 tickets since 1 December were held for design review through spec block, most of them shown red at the plan stage.

## Log

- 2026-12-17 created
- 2026-12-18 08:32 — autopilot on
- 2026-12-18 08:34 — proposal gate passed; awaiting human approval
- 2026-12-18 08:46 — proposal approved by Toni Badertscher
- 2026-12-18 08:46 — proposal → design
- 2026-12-18 08:49 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-18 08:49 — blocked: Design ready for review (design.md; gate passes). Key decisions: approvals.design true, no new review state; request-changes keeps the stage and its earlier approvals, refuses blocked or non-awaiting tickets; outstanding feedback in three optional front-matter keys, cleared when the gate next passes; hook reserves the command for humans; oms-knowledge-base added as a module for delivery/spec-driven-development.md. Also needed before implementation: autopilot off for this ticket, because the hook denies edits to specs/tools and specs/config.json while a ticket is on autopilot. Unblock to continue with the plan.
- 2026-12-18 08:56 — unblocked → design
- 2026-12-18 08:56 — design gate passed; awaiting human approval
- 2026-12-18 09:04 — design approved by Toni Badertscher
- 2026-12-18 09:04 — design → plan
- 2026-12-18 09:04 — plan → implement
- 2026-12-18 09:04 — blocked: Plan done (10 tasks). Implementation cannot start: T-1 onwards edit specs/tools, which the PreToolUse hook denies while a ticket is on autopilot, and SPEC-0153 is the only one on autopilot. Needed: switch autopilot off for SPEC-0153 (cockpit toggle or spec autopilot SPEC-0153 off), then unblock. I continue through implement and verify without autopilot.
- 2026-12-18 09:06 — unblocked → implement
- 2026-12-18 09:08 — autopilot off
- 2026-12-18 13:02 — verify run: pass
- 2026-12-18 13:02 — implement → verify
- 2026-12-18 13:11 — reopened at implement: Review: the adjusted SPEC-0086 AC-1 test fails whenever a live ticket has feedback outstanding (major); minor: untested clearing in reopen and withdraw, line separators in feedback, undefined document name for stages without one, stale spec-new skill and specs/docs texts, two proxy assertions
- 2026-12-18 13:19 — verify run: pass
- 2026-12-18 13:19 — implement → verify
- 2026-12-18 13:22 — verify → done
- 2026-12-19 16:52 — archived
- 2026-12-19 16:52 — archived
- 2026-12-20 06:31 — archived
