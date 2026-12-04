---
id: SPEC-0105
title: Enforce account entitlements on queries and streams
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-streaming-service]
approvals: []
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0105 — Enforce account entitlements on queries and streams

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Enforce account entitlements on queries and streams, so a reader sees only the orders and executions of the accounts they are entitled to. Depends on the authentication ticket. Closes S-4. (Review 2026-12-04, ticket 11)

## Log

- 2026-12-04 created
