---
id: SPEC-0101
title: Rerun the load baseline on a committed build
type: spike
status: proposal
awaiting:
autopilot: false
modules: [oms-core, oms-exchange-simulator, oms-knowledge-base]
approvals: []
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0101 — Rerun the load baseline on a committed build

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Rerun the load suite on a committed build, three runs each at 500 and 5000 orders, and record which hop limits throughput: the outbox relay, the simulator or the command consumer. (Review 2026-12-04, ticket 7)

## Log

- 2026-12-04 created
