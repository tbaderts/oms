---
id: SPEC-0145
title: Require command ids on the REST command API
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-ui, mission-control, oms-knowledge-base]
approvals: []
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0145 — Require command ids on the REST command API

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A REST client that retries after a timeout cannot apply a command twice. The command API requires commandId on every command except the create, or accepts an Idempotency-Key header and copies it in. oms-core generates a correlationId at the boundary when the caller sends none. A fill resent with the same execId answers 409 duplicate-command, like a resent commandId, not 400. The contract changes first, in oms-contracts, and the clients in this repository send the ids. Closes R-6. (Review 2026-12-16)

## Log

- 2026-12-17 created
