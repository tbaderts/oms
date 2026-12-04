---
id: SPEC-0097
title: Authenticate the command and query APIs
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-ui, oms-exchange-simulator]
approvals: []
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0097 — Authenticate the command and query APIs

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Authenticate the command and query APIs as an OAuth2 resource server and record the caller as the principal of each event, so the audit trail says who entered or changed an order. Closes S-1 and S-2. (Review 2026-12-04, ticket 3)

## Log

- 2026-12-04 created
