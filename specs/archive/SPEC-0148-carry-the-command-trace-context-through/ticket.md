---
id: SPEC-0148
title: Carry the command trace context through the outbox
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0148 — Carry the command trace context through the outbox

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A consumer's trace leads back to the command that caused the message. The outbox row stores the command's traceparent next to correlation_id, and the relay's publish span continues that trace, or carries a span link to it, and takes its sampling decision. logging-and-tracing.md is updated, since it records the split as a choice. Closes R-12. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:22 — proposal approved by Toni Badertscher
- 2026-12-19 14:22 — proposal → design
- 2026-12-19 15:11 — design gate passed; awaiting human approval
- 2026-12-19 16:46 — design approved by Toni Badertscher
- 2026-12-19 16:46 — design → plan
- 2026-12-19 17:06 — plan → implement
- 2026-12-25 15:26 — verify run: pass
- 2026-12-25 15:26 — implement → verify
- 2026-12-25 15:26 — verify → done
- 2026-12-26 07:53 — archived
