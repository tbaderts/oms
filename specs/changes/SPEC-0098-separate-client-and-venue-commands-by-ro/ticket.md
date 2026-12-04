---
id: SPEC-0098
title: Separate client and venue commands by role
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-core, oms-contracts]
approvals: []
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0098 — Separate client and venue commands by role

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Separate client commands from venue commands by role, and restrict the actuator and admin endpoints, so a client cannot accept, reject, fill, bust or correct its own orders. Follows the authentication ticket. Closes S-1 and S-3. (Review 2026-12-04, ticket 4)

## Log

- 2026-12-04 created
