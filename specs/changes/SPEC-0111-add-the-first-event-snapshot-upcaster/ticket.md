---
id: SPEC-0111
title: Add the first event snapshot upcaster
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: []
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0111 — Add the first event snapshot upcaster

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Write and test the first upcaster for order event snapshots, so that a rename or type change of an Order field can be made without breaking the reading of older events. Closes C-5. (Review 2026-12-04, ticket 17)

## Log

- 2026-12-04 created
