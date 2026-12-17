---
id: SPEC-0160
title: Report process metrics with spec stats
type: feature
status: proposal
awaiting:
autopilot: false
modules: [spec-tooling]
approvals: []
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0160 — Report process metrics with spec stats

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Do we need evals for our skills? Start with measurement: a spec stats command that reports, from the ticket logs and evidence files, the lead time per stage, the human wait, verify runs and failed runs per ticket, reopens by cause, blocks by reason and verify command durations, as text and as JSON, so that a change to a skill or to the engine can be judged by its effect. From the spec process analysis of 2026-12-17, which computed these numbers by hand.

## Log

- 2026-12-17 created
