---
id: SPEC-0148
title: Carry the command trace context through the outbox
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: []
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
