---
id: SPEC-0106
title: Replace command switches with one registry
type: refactor
status: proposal
awaiting:
autopilot: false
modules: [oms-core]
approvals: []
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0106 — Replace command switches with one registry

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Declare each command type once in a registry, with its Avro mapping, its order id and its processor, replacing the three hand-written switches in CommandListener and CommandDispatcher and the inline fully qualified class names. Closes C-3 and C-7. (Review 2026-12-04, ticket 12)

## Log

- 2026-12-04 created
