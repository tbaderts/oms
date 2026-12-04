---
id: SPEC-0109
title: Enforce architecture policies in the build
type: chore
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

# SPEC-0109 — Enforce architecture policies in the build

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Add architecture tests for policies P-06, P-09, P-10 and P-11 and a coverage report to the build, and port JsonHelper to Jackson 3, so these policies fail the build instead of relying on review. Closes TD-1 and C-8. (Review 2026-12-04, ticket 15)

## Log

- 2026-12-04 created
