---
id: SPEC-0102
title: Make order validation rule-based and complete
type: feature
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

# SPEC-0102 — Make order validation rule-based and complete

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Turn order validation into data-driven rules with one test per rule, and add the missing checks: positive price and stop price, and instrument and account checked against reference data. Closes C-2 and TD-4. (Review 2026-12-04, ticket 8)

## Log

- 2026-12-04 created
