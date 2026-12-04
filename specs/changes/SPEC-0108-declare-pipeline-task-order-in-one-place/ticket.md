---
id: SPEC-0108
title: Declare pipeline task order in one place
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

# SPEC-0108 — Declare pipeline task order in one place

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Declare the task order of each pipeline in one place, and remove the per-task order numbers and the copied processor result classes, so a pipeline can be read and reviewed as one sequence. Closes C-4 and C-9. (Review 2026-12-04, ticket 14)

## Log

- 2026-12-04 created
