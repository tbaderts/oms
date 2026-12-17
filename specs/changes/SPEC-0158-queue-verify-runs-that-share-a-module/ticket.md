---
id: SPEC-0158
title: Queue verify runs that share a module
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

# SPEC-0158 — Queue verify runs that share a module

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I would like to run more in parallel; now I do many things sequentially to avoid conflicts. Two sessions that run spec verify in the same module delete each other's build output and the run fails, and the oms-core integration tests time out when several heavy runs share the machine. Make spec verify wait in a queue for a module that another run is using, and for modules marked as heavy for the whole machine, and show that a run is queued and behind which ticket.

## Log

- 2026-12-17 created
