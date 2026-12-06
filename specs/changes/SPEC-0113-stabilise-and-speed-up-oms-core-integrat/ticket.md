---
id: SPEC-0113
title: Stabilise and speed up oms-core integration tests
type: fix
status: proposal
awaiting:
autopilot: false
modules: [oms-core]
approvals: []
owner: Toni Badertscher
created: 2026-12-06
blocked_from:
blocked_reason:
---

# SPEC-0113 — Stabilise and speed up oms-core integration tests

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

oms-core's integration tests time out under load (OutboxNudge, Replica, TwoInstance, PointerOutbox, Projection) and TwoInstanceIntegrationTest#contentionLeavesNothingDeadLettered is timing-dependent, so a red integration run has to be re-run alone before it is believed. Make these tests deterministic under load, and reuse Spring contexts across integration classes to cut start-ups, so integrationTest is reliable and faster. From SPEC-0091 and SPEC-0093 follow-ups and the SPEC-0097..0111 batch.

## Log

- 2026-12-06 created
