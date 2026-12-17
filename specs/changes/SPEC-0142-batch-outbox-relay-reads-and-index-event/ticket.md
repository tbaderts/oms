---
id: SPEC-0142
title: Batch outbox relay reads and index event versions
type: fix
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

# SPEC-0142 — Batch outbox relay reads and index event versions

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A published message costs the same whatever the number of events of its order. order_events gets an index on (order_id, version) in place of idx_order_events_order_id. The relay reads a batch's snapshots and executions in one query each and deletes the acknowledged rows in one statement. Then OUTBOX_BATCH_SIZE is raised, and the relay's throughput is measured before and after. Closes R-19. (Review 2026-12-16)

## Log

- 2026-12-17 created
